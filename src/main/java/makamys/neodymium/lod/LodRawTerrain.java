package makamys.neodymium.lod;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;
import net.minecraft.src.*;

/**
 * GPU-backed full-resolution (L0/L1/L2) terrain surface sampler.
 * Computes the exact 5x17x5 density lattice on the GPU via LodGpuNoise, reuses the
 * 10x10 biome window via LodBiomePoint (avoiding getBiomeGenAt(16x16)), and extracts
 * the top surface directly without allocating or scanning a 32,768-block array.
 * Returns null on rare ambiguous/overhang/bedrock columns so the caller falls back
 * to full RawTerrain generation with 100% parity.
 */
final class LodRawTerrain implements LodGpuNoise.ColumnBatch {
    private static final int COLUMNS = 25;
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        final BiomeGenBase[] biomes = new BiomeGenBase[10 * 10];
        final double[] density = new double[COLUMNS * 17];
        final double[] column = new double[17];
        double[] stoneNoise;
    }

    final LodNoiseModel model;
    final int cx, cz;
    private final float[] base = new float[COLUMNS];
    private final float[] variation = new float[COLUMNS];
    private final BiomeGenBase uniformBiome;
    private final byte[] biomeIds;

    LodRawTerrain(WorldChunkManager manager, LodNoiseModel model, int cx, int cz) {
        this.model = model;
        this.cx = cx;
        this.cz = cz;
        Scratch sc = SCRATCH.get();
        BiomeGenBase[] biomes = manager.getBiomesForGeneration(sc.biomes, cx * 4 - 2, cz * 4 - 2, 10, 10);
        BiomeGenBase first = biomes[0];
        boolean uniform = true;
        for (int i = 1; i < 100; ++i) {
            if (biomes[i] != first) { uniform = false; break; }
        }
        if (uniform) {
            uniformBiome = first;
            biomeIds = null;
            float b = (first.minHeight * 4f - 1f) / 8f;
            float v = first.maxHeight * .9f + .1f;
            Arrays.fill(base, b);
            Arrays.fill(variation, v);
        } else {
            uniformBiome = null;
            biomeIds = new byte[256];
            float[] weight = LodSparseTerrain.WEIGHT;
            for (int x = 0; x < 5; ++x) {
                for (int z = 0; z < 5; ++z) {
                    int idx = x * 5 + z;
                    float v = 0, b = 0, total = 0;
                    BiomeGenBase center = biomes[x + 2 + (z + 2) * 10];
                    for (int dx = -2; dx <= 2; ++dx) {
                        for (int dz = -2; dz <= 2; ++dz) {
                            BiomeGenBase neighbor = biomes[x + dx + 2 + (z + dz + 2) * 10];
                            float w = weight[dx + 2 + (dz + 2) * 5] / (neighbor.minHeight + 2f);
                            if (neighbor.minHeight > center.minHeight) w /= 2f;
                            v += neighbor.maxHeight * w;
                            b += neighbor.minHeight * w;
                            total += w;
                        }
                    }
                    v /= total;
                    b /= total;
                    variation[idx] = v * .9f + .1f;
                    base[idx] = (b * 4f - 1f) / 8f;
                }
            }
            LodBiomePoint point = model.biomePoint;
            int bx0 = cx * 4 - 2, bz0 = cz * 4 - 2, wx0 = cx * 16, wz0 = cz * 16;
            for (int z = 0; z < 16; ++z) {
                int row = z * 16;
                for (int x = 0; x < 16; ++x) {
                    biomeIds[row + x] = (byte) point.at(biomes, 10, bx0, bz0, wx0 + x, wz0 + z).biomeID;
                }
            }
        }
    }

    @Override public LodNoiseModel model() { return model; }
    @Override public int columns() { return COLUMNS; }
    @Override public void writeInputs(ByteBuffer upload) {
        int ox = cx * 4, oz = cz * 4;
        for (int x = 0; x < 5; ++x) {
            for (int z = 0; z < 5; ++z) {
                upload.putInt(ox).putInt(oz).putInt(x).putInt(z);
            }
        }
    }

    /** Qualification oracle only. */
    double[] referenceNoise() {
        double[] result = new double[COLUMNS * 52];
        int ox = cx * 4, oz = cz * 4;
        for (int group = 0; group < 4; ++group) {
            int height = group == 3 ? 1 : 17;
            double[] noise = model.generators[group].generateNoiseOctaves(null, ox, group == 3 ? 10 : 0, oz, 5, height, 5,
                    LodNoiseModel.scale(group, false), LodNoiseModel.scale(group, true), LodNoiseModel.scale(group, false));
            for (int col = 0; col < 25; ++col) {
                System.arraycopy(noise, col * height, result, col * 52 + (group == 3 ? 51 : group * 17), height);
            }
        }
        return result;
    }

    /**
     * Extract exact 16x16 top surface from GPU density noise.
     * Returns null if any column requires full 32,768-block RawTerrain fallback.
     */
    LodSample finish(double[] noise, int offset, NoiseGeneratorOctaves stoneGen) {
        Objects.checkFromIndexSize(offset, COLUMNS * 52, noise.length);
        Scratch workspace = SCRATCH.get();
        double[] density = workspace.density;
        double[] col = workspace.column;
        for (int i = 0; i < COLUMNS; ++i) {
            int field = offset + i * 52;
            double depth = noise[field + 51] / 8000;
            if (depth < 0) depth = -depth * .3;
            depth = depth * 3 - 2;
            if (depth < 0) {
                depth /= 2;
                if (depth < -1) depth = -1;
                depth /= 1.4;
                depth /= 2;
            } else {
                if (depth > 1) depth = 1;
                depth /= 8;
            }
            for (int y = 0; y < 17; ++y) {
                double b = base[i];
                b += depth * .2;
                b = b * 17 / 16;
                double mid = 17 / 2.0 + b * 4;
                double vertical = (y - mid) * 12 * 128 / 128 / variation[i];
                if (vertical < 0) vertical *= 4;
                double lo = noise[field + y] / 512;
                double hi = noise[field + 17 + y] / 512;
                double mix = (noise[field + 34 + y] / 10 + 1) / 2;
                double value = mix < 0 ? lo : mix > 1 ? hi : lo + (hi - lo) * mix;
                value -= vertical;
                if (y > 13) {
                    double fade = (float) (y - 13) / 3f;
                    value = value * (1 - fade) + -10 * fade;
                }
                density[i * 17 + y] = value;
            }
        }
        double[] stoneNoise = workspace.stoneNoise = stoneGen.generateNoiseOctaves(
                workspace.stoneNoise, cx * 16, cz * 16, 0, 16, 16, 1, 0.0625, 0.0625, 0.0625);
        LodSample s = LodSample.borrowSparse(cx, cz);
        s.minLevel = 0;
        for (int z = 0; z < 16; ++z) {
            int gz = z >> 2, lz = z & 3, row = z * 16;
            for (int x = 0; x < 16; ++x) {
                int gx = x >> 2, lx = x & 3, i = row + x;
                int c00 = (gx * 5 + gz) * 17, c01 = c00 + 17;
                int c10 = ((gx + 1) * 5 + gz) * 17, c11 = c10 + 17;
                for (int y = 0; y <= 16; ++y) {
                    double a = density[c00 + y], b = density[c01 + y];
                    double ax = (density[c10 + y] - a) * 0.25;
                    double bx = (density[c11 + y] - b) * 0.25;
                    for (int k = 0; k < lx; ++k) { a += ax; b += bx; }
                    double dz = (b - a) * 0.25;
                    for (int k = 0; k < lz; ++k) a += dz;
                    col[y] = a;
                }
                int top = -1;
                outer: for (int y = 15; y >= 0; --y) {
                    if (Math.max(col[y], col[y + 1]) <= -1e-9) continue;
                    double step = (col[y + 1] - col[y]) * 0.125;
                    for (int sy = 7; sy >= 0; --sy) {
                        double d = col[y] + step * sy;
                        if (Math.abs(d) < 1e-9) { LodSample.recycle(s); return null; }
                        if (d > 0) { top = y * 8 + sy; break outer; }
                    }
                }
                if (top <= 5) { LodSample.recycle(s); return null; }
                double thickness = stoneNoise[z + x * 16] / 3.0 + 3.0;
                if (thickness >= 0.75 && thickness < 1.0) { LodSample.recycle(s); return null; }
                boolean thin = thickness < 1.0;
                BiomeGenBase biome = uniformBiome != null ? uniformBiome : BiomeGenBase.biomeList[biomeIds[i] & 255];
                if ((thin || biome.topBlock == 0) && top >= 62) {
                    if (top == 62) { LodSample.recycle(s); return null; }
                    int below = top - 1;
                    double d = col[below >> 3] + (col[(below >> 3) + 1] - col[below >> 3]) * (below & 7) * 0.125;
                    if (d <= 1e-9) { LodSample.recycle(s); return null; }
                }
                int h = top + 1, id, meta;
                s.biome[i] = (byte) biome.biomeID;
                if (h <= 62) {
                    s.depth[i] = (byte) (63 - h);
                    s.floorBlock[i] = (short) (thin ? Block.stone.blockID : biome.fillerBlock);
                    s.floorMeta[i] = biome.fillerBlockMetadata;
                    h = 63; id = Block.waterStill.blockID; meta = 0;
                } else {
                    s.depth[i] = 0;
                    s.floorBlock[i] = 0;
                    s.floorMeta[i] = 0;
                    if (thin || biome.topBlock == 0) {
                        --h;
                        id = thin ? Block.stone.blockID : biome.fillerBlock;
                        meta = thin ? 0 : biome.fillerBlockMetadata;
                    } else {
                        id = biome.topBlock;
                        meta = biome.topBlockMetadata;
                    }
                }
                s.height[i] = s.groundHeight[i] = (short) h;
                s.block[i] = s.sideBlock[i] = s.groundBlock[i] = (short) id;
                s.meta[i] = s.sideMeta[i] = s.groundMeta[i] = (byte) meta;
            }
        }
        return s;
    }
}

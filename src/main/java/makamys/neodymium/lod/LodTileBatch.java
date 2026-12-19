package makamys.neodymium.lod;

import java.nio.ByteBuffer;
import java.util.Objects;
import net.minecraft.src.*;
import static makamys.neodymium.lod.LodMath.*;

/**
 * Tile-level batched GPU terrain generator for unvisited coarse tiles (L3+).
 * Generates all missing cells (up to 256) of a tile in ONE biome pass, ONE GPU noise
 * submission, ONE worker reduction/decoration pass, and ONE client tile write —
 * eliminating 64x (L3) to 256x (L4+) per-chunk overhead.
 */
final class LodTileBatch implements LodGpuNoise.ColumnBatch {
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        BiomeGenBase[] biomes35 = new BiomeGenBase[35 * 35];
        BiomeGenBase[] biomes65 = new BiomeGenBase[65 * 65];
        BiomeGenBase[] biomes6 = new BiomeGenBase[6 * 6];
        final double[] column = new double[17];
        final LodDecorator.CoarseCell cell = new LodDecorator.CoarseCell();
    }

    /** Immutable worker output applied in one tight loop on the client thread. */
    static final class Result {
        final long tileKey;
        final int level, tx, tz, count, colorVersion;
        final byte[] cellIdx;
        final short[] height, topState, sideState, ground;
        final int[] color, aux, groundColor;

        Result(long tileKey, int level, int tx, int tz, int count, int colorVersion, byte[] cellIdx) {
            this.tileKey = tileKey;
            this.level = level;
            this.tx = tx;
            this.tz = tz;
            this.count = count;
            this.colorVersion = colorVersion;
            this.cellIdx = cellIdx;
            this.height = new short[count];
            this.topState = new short[count];
            this.sideState = new short[count];
            this.ground = new short[count];
            this.color = new int[count];
            this.aux = new int[count];
            this.groundColor = new int[count];
        }
    }

    final LodNoiseModel model;
    final long tileKey;
    final int level, tx, tz, count;
    private final byte[] cellIdx;
    private final int[] originX, originZ, baseX, baseZ;
    private final float[] base, variation;
    private final BiomeGenBase[] points;

    LodTileBatch(WorldChunkManager manager, LodNoiseModel model, int level, int tx, int tz, byte[] missingCells, int count) {
        if (level < 3) throw new IllegalArgumentException("Tile batch requires level >= 3, got " + level);
        this.model = model;
        this.level = level;
        this.tx = tx;
        this.tz = tz;
        this.tileKey = tileKey(level, tx, tz);
        this.count = count;
        this.cellIdx = missingCells;
        this.originX = new int[count];
        this.originZ = new int[count];
        this.baseX = new int[count];
        this.baseZ = new int[count];
        this.base = new float[count];
        this.variation = new float[count];
        this.points = new BiomeGenBase[count];

        Scratch sc = SCRATCH.get();
        LodBiomePoint point = model.biomePoint;

        if (level == 3) {
            int ox = (tx << 5) - 1, oz = (tz << 5) - 1;
            BiomeGenBase[] b = sc.biomes35 = manager.getBiomesForGeneration(sc.biomes35, ox, oz, 35, 35);
            BiomeGenBase first = b[0];
            boolean uniform = true;
            for (int k = 1; k < 35 * 35; ++k) { if (b[k] != first) { uniform = false; break; } }
            float ub = (first.minHeight * 4f - 1f) / 8f, uv = first.maxHeight * .9f + .1f;
            for (int n = 0; n < count; ++n) {
                int ci = missingCells[n] & 255;
                int i = ci & 15, j = ci >> 4;
                int bx = (tx << 7) + (i << 3), bz = (tz << 7) + (j << 3);
                int px = bx + 4, pz = bz + 4;
                baseX[n] = bx; baseZ[n] = bz;
                originX[n] = px >> 2; originZ[n] = pz >> 2;
                if (uniform) {
                    base[n] = ub; variation[n] = uv; points[n] = first;
                } else {
                    smooth(n, b, 35, (originX[n] - ox) - 2, (originZ[n] - oz) - 2);
                    points[n] = point.at(b, 35, ox, oz, px, pz);
                }
            }
        } else if (level == 4) {
            int ox = tx << 6, oz = tz << 6;
            BiomeGenBase[] b = sc.biomes65 = manager.getBiomesForGeneration(sc.biomes65, ox, oz, 65, 65);
            BiomeGenBase first = b[0];
            boolean uniform = true;
            for (int k = 1; k < 65 * 65; ++k) { if (b[k] != first) { uniform = false; break; } }
            float ub = (first.minHeight * 4f - 1f) / 8f, uv = first.maxHeight * .9f + .1f;
            for (int n = 0; n < count; ++n) {
                int ci = missingCells[n] & 255;
                int i = ci & 15, j = ci >> 4;
                int bx = (tx << 8) + (i << 4), bz = (tz << 8) + (j << 4);
                int px = bx + 8, pz = bz + 8;
                baseX[n] = bx; baseZ[n] = bz;
                originX[n] = px >> 2; originZ[n] = pz >> 2;
                if (uniform) {
                    base[n] = ub; variation[n] = uv; points[n] = first;
                } else {
                    smooth(n, b, 65, (originX[n] - ox) - 2, (originZ[n] - oz) - 2);
                    points[n] = point.at(b, 65, ox, oz, px, pz);
                }
            }
        } else {
            for (int n = 0; n < count; ++n) {
                int ci = missingCells[n] & 255;
                int i = ci & 15, j = ci >> 4;
                int cx = coarseSampleChunk(level, tx, i), cz = coarseSampleChunk(level, tz, j);
                int bx = cx << 4, bz = cz << 4;
                int px = bx + 8, pz = bz + 8;
                int gx = px >> 2, gz = pz >> 2;
                baseX[n] = bx; baseZ[n] = bz;
                originX[n] = gx; originZ[n] = gz;
                BiomeGenBase[] b = sc.biomes6 = manager.getBiomesForGeneration(sc.biomes6, gx - 2, gz - 2, 6, 6);
                smooth(n, b, 6, 0, 0);
                points[n] = point.at(b, 6, gx - 2, gz - 2, px, pz);
            }
        }
    }

    private void smooth(int index, BiomeGenBase[] biomes, int stride, int x, int z) {
        float v = 0, b = 0, total = 0;
        BiomeGenBase center = biomes[x + 2 + (z + 2) * stride];
        float[] weight = LodSparseTerrain.WEIGHT;
        for (int dx = -2; dx <= 2; ++dx) {
            for (int dz = -2; dz <= 2; ++dz) {
                BiomeGenBase neighbor = biomes[x + dx + 2 + (z + dz + 2) * stride];
                float w = weight[dx + 2 + (dz + 2) * 5] / (neighbor.minHeight + 2f);
                if (neighbor.minHeight > center.minHeight) w /= 2f;
                v += neighbor.maxHeight * w;
                b += neighbor.minHeight * w;
                total += w;
            }
        }
        v /= total;
        b /= total;
        variation[index] = v * .9f + .1f;
        base[index] = (b * 4f - 1f) / 8f;
    }

    @Override public LodNoiseModel model() { return model; }
    @Override public int columns() { return count; }
    @Override public void writeInputs(ByteBuffer upload) {
        for (int col = 0; col < count; ++col) {
            upload.putInt(originX[col]).putInt(originZ[col]).putInt(0).putInt(0);
        }
    }

    /** Reduces GPU noise + decorates + resolves colors directly on the worker thread. */
    Result finish(double[] noise, int offset) {
        Objects.checkFromIndexSize(offset, count * 52, noise.length);
        int colorVersion = LodColors.version;
        Scratch sc = SCRATCH.get();
        double[] col = sc.column;
        LodDecorator.CoarseCell cell = sc.cell;
        Result res = new Result(tileKey, level, tx, tz, count, colorVersion, cellIdx);
        int side = level == 3 ? 8 : 16;

        for (int n = 0; n < count; ++n) {
            int field = offset + n * 52;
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
            float baseVal = base[n], varVal = variation[n];
            for (int y = 0; y < 17; ++y) {
                double b = baseVal;
                b += depth * .2;
                b = b * 17 / 16;
                double mid = 17 / 2.0 + b * 4;
                double vertical = (y - mid) * 12 * 128 / 128 / varVal;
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
                col[y] = value;
            }
            int top = 0;
            outer: for (int y = 15; y >= 0; --y) {
                for (int sy = 7; sy >= 0; --sy) {
                    if (col[y] + (col[y + 1] - col[y]) * sy * .125 > 0) {
                        top = y * 8 + sy;
                        break outer;
                    }
                }
            }
            BiomeGenBase biome = points[n];
            int h = top + 1;
            int id = h <= 62 ? Block.waterStill.blockID : biome.topBlock;
            int meta = h <= 62 ? 0 : biome.topBlockMetadata;
            if (id == 0) { id = biome.fillerBlock; meta = biome.fillerBlockMetadata; --h; }
            int waterDepth = Math.max(0, 63 - h);
            if (waterDepth > 0) h = 63;

            LodDecorator.decorateAndReduceCell(biome, baseX[n], baseZ[n], side,
                    h, id, meta, waterDepth, biome.fillerBlock, biome.fillerBlockMetadata, cell);

            res.height[n] = cell.height;
            res.topState[n] = cell.topState;
            res.sideState[n] = cell.sideState;
            res.color[n] = cell.color;
            res.aux[n] = cell.aux;
            res.ground[n] = cell.ground;
            res.groundColor[n] = cell.groundColor;
        }
        return res.colorVersion == LodColors.version ? res : null;
    }
}

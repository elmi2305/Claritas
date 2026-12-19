/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import net.minecraft.src.*;

/**
 * Cheap stand-in for the world generator's decoration pass, applied to samples of chunks that haven't
 * been decorated (generated for LOD only, or saved but not yet populated). Without it, forests would show
 * up as bare grass and cold biomes without snow and ice, which doesn't match the real terrain next to them.
 * <p>
 * Trees are placed on a jittered 5x5 grid with the density of the biome's {@code treesPerChunk}, using a
 * deterministic hash, so the result is stable (but not identical to where the real trees will grow).
 * Cold biomes get snow on top and ice on water, like vanilla's freezing pass. Thread-safe.
 */
public final class LodDecorator {
    private static final int GRID = 5;
    static final boolean RASTER_COARSE_CANOPIES=Boolean.parseBoolean(System.getProperty("neodymium.lod.rasterCoarseCanopies","true"));
    private static final ThreadLocal<long[]> CANOPY_SCRATCH=ThreadLocal.withInitial(()->new long[256]);

    private LodDecorator() {}

    private static final boolean DEBUG_OFF = Boolean.getBoolean("neodymium.lod.debugNoDecorate");

    public static void decorate(LodSample s) {
        decorate(s,15);
    }

    /** Population writes at +8,+8: four different populators contribute to a chunk. */
    public static void decorate(LodSample s,int missingQuadrants) {
        if (DEBUG_OFF || !LodManager.allowsSyntheticDecoration())
            return;
        int snowId = Block.snow != null ? Block.snow.blockID : -1;
        int iceId = Block.ice != null ? Block.ice.blockID : -1;
        int leavesId = Block.leaves != null ? Block.leaves.blockID : -1;
        int grassId = Block.grass != null ? Block.grass.blockID : -1;
        int dirtId = Block.dirt != null ? Block.dirt.blockID : -1;
        int baseX = s.chunkX << 4, baseZ = s.chunkZ << 4;
        boolean uniform = missingQuadrants == 15 && uniformBiome(s.biome);
        if (uniform) {
            BiomeGenBase b0 = biome(s.biome[0]);
            if (b0 != null && treeThreshold(b0) == 0 && b0.getFloatTemperature() >= 0.15f) return;
        }
        boolean tryRaster = RASTER_COARSE_CANOPIES && uniform;
        long[] canopyOffsets=null;

        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                if((missingQuadrants & (1<<((x>=8?1:0)+(z>=8?2:0))))==0)continue;
                int i = z << 4 | x;
                int ground = s.height[i];
                if (ground <= 0)
                    continue;
                BiomeGenBase biome = biome(s.biome[i]);
                if (biome == null)
                    continue;
                int id = s.block[i];

                if (leavesId > 0 && (id == grassId || id == dirtId)) {
                    if (tryRaster) {
                        tryRaster=false;
                        if (treeThreshold(biome)>0)
                            canopyOffsets=rasterCanopies(biome,baseX,baseZ);
                    }
                    long offsets=canopyOffsets==null?canopyAt(biome,baseX+x,baseZ+z):canopyOffsets[i];
                    long packed=offsets+((long)ground<<32)+ground;
                    int canopy = (int) (packed & 0xFFFF);
                    int under = (int) (packed >>> 32);
                    if (canopy > ground) {
                        s.trunk[i] = (byte) (packed >>> 16 & 1);
                        s.groundHeight[i] = (short) ground;
                        s.groundBlock[i] = (short) id;
                        s.groundMeta[i] = s.meta[i];
                        if (under > ground && under <= ground + 3 && under < canopy - 4) {
                            // A smaller tree's crown under the big one: that is what shows below it.
                            s.groundHeight[i] = (short) under;
                            s.groundBlock[i] = (short) leavesId;
                            s.groundMeta[i] = (byte) leafType(biome, baseX + x, baseZ + z);
                        }
                        s.height[i] = (short) canopy;
                        s.block[i] = (short) leavesId;
                        s.meta[i] = (byte) leafType(biome, baseX + x, baseZ + z);
                        s.sideBlock[i] = s.block[i];
                        s.sideMeta[i] = s.meta[i];
                        id = leavesId;
                    }
                }

                if (biome.getFloatTemperature() < 0.15f) {
                    Block b = id > 0 && id < Block.blocksList.length ? Block.blocksList[id] : null;
                    if (b != null && b.blockMaterial == Material.water) {
                        if (iceId > 0) {
                            s.block[i] = s.sideBlock[i] = (short) iceId;
                            s.meta[i] = s.sideMeta[i] = 0;
                            // Keep the sampled sea floor under translucent ice.
                        }
                    } else if (snowId > 0 && b != null && b.blockMaterial != Material.lava
                            && b.blockMaterial != Material.ice && id != snowId) {
                        if (s.groundHeight[i] < s.height[i] || s.groundBlock[i] == id) {
                            s.groundBlock[i] = (short) snowId; // snow on the ground under the trees too
                            s.groundMeta[i] = 0;
                        }
                        // Snow layer on top; the block below keeps showing on the sides.
                        s.sideBlock[i] = (short) id;
                        s.sideMeta[i] = s.meta[i];
                        s.block[i] = (short) snowId;
                        s.meta[i] = 0;
                        s.height[i]++; // A layer occupies the block above the original surface.
                    }
                }
            }
        }
    }

    private static BiomeGenBase biome(byte id) {
        int b = id & 255;
        return b < BiomeGenBase.biomeList.length ? BiomeGenBase.biomeList[b] : null;
    }

    private static boolean uniformBiome(byte[] biomes) {
        byte first=biomes[0];
        for (int i=1;i<biomes.length;++i) if (biomes[i]!=first) return false;
        return true;
    }

    private static int treeThreshold(BiomeGenBase biome) {
        if (biome.theBiomeDecorator==null || biome.theBiomeDecorator.treesPerChunk<=0) return 0;
        return (int)(Math.min(.75,biome.theBiomeDecorator.treesPerChunk*(double)(GRID*GRID)/256)*65536);
    }

    private enum Crown {
        BROADLEAF(2,5,3), CONIFER(2,7,3), SHRUB(2,1,1), JUNGLE(2,5,7), GIANT_JUNGLE(4,12,7), TALL_JUNGLE(3,8,3);

        final int radius,minHeight,heightMask;
        Crown(int radius,int minHeight,int heightMask) {
            this.radius=radius;
            this.minHeight=minHeight;
            this.heightMask=heightMask;
        }
        int height(int hash){return minHeight+((hash>>>20)&heightMask);}
    }

    private static Crown crown(int hash,boolean conifer,boolean jungle) {
        if (!jungle) return conifer?Crown.CONIFER:Crown.BROADLEAF;
        int type=(hash>>>24)&15;
        if (type<7) return Crown.SHRUB;
        if (type<13) return Crown.JUNGLE;
        return type==13?Crown.GIANT_JUNGLE:Crown.TALL_JUNGLE;
    }

    private static int jitteredCenter(int cell,int bits) {return cell*GRID+1+(bits&3)%3;}

    private static long canopyAt(BiomeGenBase biome,int wx,int wz) {
        int threshold=treeThreshold(biome);
        if (threshold==0) return 0;
        boolean conifer=isConifer(biome),jungle=biome instanceof BiomeGenJungle;
        int gx0=Math.floorDiv(wx,GRID),gz0=Math.floorDiv(wz,GRID);
        long tops=0;
        for (int gz = gz0 - 1; gz <= gz0 + 1; gz++) {
            for (int gx = gx0 - 1; gx <= gx0 + 1; gx++) {
                int h=hash(gx,gz);
                if ((h&0xffff)>=threshold) continue;
                Crown shape=crown(h,conifer,jungle);
                tops=merge(tops,contribution(wx,wz,jitteredCenter(gx,h>>>16),jitteredCenter(gz,h>>>18),
                        shape,shape.height(h),conifer));
            }
        }
        return tops;
    }

    /** Walk the same tree grid in tie-breaking order and visit only each crown's block bounds. */
    private static long[] rasterCanopies(BiomeGenBase biome,int baseX,int baseZ) {
        long[] tops=CANOPY_SCRATCH.get();
        java.util.Arrays.fill(tops,0);
        int threshold=treeThreshold(biome);
        boolean conifer=isConifer(biome),jungle=biome instanceof BiomeGenJungle;
        int firstX=Math.floorDiv(baseX,GRID)-1,firstZ=Math.floorDiv(baseZ,GRID)-1;
        int lastX=Math.floorDiv(baseX+15,GRID)+1,lastZ=Math.floorDiv(baseZ+15,GRID)+1;
        for (int gz=firstZ;gz<=lastZ;++gz) for (int gx=firstX;gx<=lastX;++gx) {
            int h=hash(gx,gz);
            if ((h&0xffff)>=threshold) continue;
            Crown shape=crown(h,conifer,jungle);
            int cx=jitteredCenter(gx,h>>>16),cz=jitteredCenter(gz,h>>>18);
            int radius=shape.radius,height=shape.height(h),extra=shape==Crown.GIANT_JUNGLE?1:0;
            // The largest crown extends into just one neighboring grid cell on each axis.
            int minX=Math.max(baseX,cx-radius),maxX=Math.min(baseX+15,cx+radius+extra);
            int minZ=Math.max(baseZ,cz-radius),maxZ=Math.min(baseZ+15,cz+radius+extra);
            for (int z=minZ;z<=maxZ;++z) for (int x=minX;x<=maxX;++x) {
                int i=(z-baseZ)*16+x-baseX;
                tops[i]=merge(tops[i],contribution(x,z,cx,cz,shape,height,conifer));
            }
        }
        return tops;
    }

    private static int contribution(int x,int z,int cx,int cz,Crown shape,int height,boolean conifer) {
        int dx=x-cx,dz=z-cz;
        if (shape==Crown.GIANT_JUNGLE) {
            // The two-block trunk occupies both the centre and its positive neighbor.
            if (dx>0) --dx;
            if (dz>0) --dz;
        }
        dx=Math.abs(dx);dz=Math.abs(dz);
        int d=Math.max(dx,dz),radius=shape.radius;
        if (d>radius || dx==radius && dz==radius || d==radius && ((hash(x,z)>>>7)&3)==0) return 0;
        int top;
        if (shape==Crown.SHRUB) top=height-(d==2?1:0);
        else if (shape==Crown.GIANT_JUNGLE) top=height-(d<=2?0:1);
        else top=height-(conifer?d*2:d<=1?0:2)
                -(!conifer&&dx==1&&dz==1&&((hash(x,z)>>>11)&1)==0?1:0);
        if (top<=0) return 0;
        return (top<<1)|(shape!=Crown.SHRUB&&d==0?1:0);
    }

    /** Lowest word is the highest crown offset, bit 16 marks a trunk, and the high word holds the runner-up. */
    private static long merge(long tops,int contribution) {
        int best=(int)tops&0xffff,top=contribution>>>1;
        if (top>best) return ((long)best<<32)|((contribution&1)<<16)|top;
        if (top>(int)(tops>>>32)) return ((long)top<<32)|(tops&0xffffffffL);
        return tops;
    }

    private static boolean isConifer(BiomeGenBase biome) {
        return biome instanceof BiomeGenTaiga || biome instanceof BiomeGenSnow || biome.getFloatTemperature() < 0.3f;
    }

    /** Vanilla leaf metadata: 0 oak, 1 spruce, 2 birch, 3 jungle. */
    private static int leafType(BiomeGenBase biome, int wx, int wz) {
        if (biome instanceof BiomeGenJungle)
            return 3;
        if (isConifer(biome))
            return 1;
        if (biome instanceof BiomeGenForest && (hash(Math.floorDiv(wx, GRID), Math.floorDiv(wz, GRID)) >>> 28) < 3)
            return 2;
        return 0;
    }

    private static int hash(int x, int z) {
        int h = x * 0x27D4EB2D ^ z * 0x165667B1;
        h ^= h >>> 15;
        h *= 0x2C1B3C6D;
        h ^= h >>> 12;
        h *= 0x297A2D39;
        h ^= h >>> 15;
        return h;
    }

    /** Thread-local scratch for fast exact coarse-cell decoration + pyramid reduction (L3: 8x8, L4+: 16x16). */
    private static final class CoarseScratch {
        final long[] tops = new long[256];
        final short[] h = new short[256], topState = new short[256], sideState = new short[256], ground = new short[256];
        final int[] color = new int[256], aux = new int[256], groundColor = new int[256];
        final int[] hs = new int[4], ks = new int[4], gs = new int[4], gks = new int[4];
    }
    private static final ThreadLocal<CoarseScratch> COARSE_SCRATCH = ThreadLocal.withInitial(CoarseScratch::new);

    static final class CoarseCell {
        short height, topState, sideState, ground;
        int color, aux, groundColor;
    }

    /**
     * Exact equivalent of LodDecorator.decorate + LodSparseReduction.resolve + LodStore.buildPyramid
     * for a uniform side*side (8x8 for L3, 16x16 for L4+) region, with zero LodSample allocations.
     */
    static void decorateAndReduceCell(BiomeGenBase biome, int baseX, int baseZ, int side,
                                      int groundH, int topId, int topMeta, int depth, int floorId, int floorMeta,
                                      CoarseCell out) {
        int biomeId = biome.biomeID & 255;
        boolean deco = !DEBUG_OFF && LodManager.allowsSyntheticDecoration();
        boolean cold = deco && biome.getFloatTemperature() < 0.15f;
        if (depth > 0) {
            int id = topId, meta = topMeta & 15;
            int iceId = Block.ice != null ? Block.ice.blockID : -1;
            if (cold && iceId > 0) { id = iceId; meta = 0; }
            out.height = (short) groundH;
            out.topState = (short) (id << 4 | meta);
            out.sideState = (short) ((floorId & 65535) << 4 | (floorMeta & 15));
            out.color = LodStore.quantize(LodColors.topColor(id, meta, biomeId));
            int floorCol = LodColors.topColor(floorId, floorMeta & 15, biomeId);
            int light = Math.max(0, 15 - 3 * (depth & 255));
            out.aux = LodStore.quantize((floorCol & 0xFFFFFF) | (light * 17) << 24);
            out.ground = (short) Math.max(0, groundH - (depth & 255));
            out.groundColor = 0;
            return;
        }
        int leavesId = Block.leaves != null ? Block.leaves.blockID : -1;
        int grassId = Block.grass != null ? Block.grass.blockID : -1;
        int dirtId = Block.dirt != null ? Block.dirt.blockID : -1;
        int snowId = Block.snow != null ? Block.snow.blockID : -1;
        int threshold = deco && leavesId > 0 && (topId == grassId || topId == dirtId) ? treeThreshold(biome) : 0;
        if (threshold == 0) {
            int h = groundH, id = topId, meta = topMeta & 15, sideId = topId, sideMeta = meta;
            int gh = groundH, gc = 0;
            if (cold && snowId > 0) {
                Block b = id > 0 && id < Block.blocksList.length ? Block.blocksList[id] : null;
                if (b != null && b.blockMaterial != Material.lava && b.blockMaterial != Material.ice && id != snowId) {
                    sideId = id; sideMeta = meta; id = snowId; meta = 0; h++;
                    gc = LodColors.topColor(snowId, 0, biomeId);
                }
            }
            out.height = (short) h;
            out.topState = (short) (id << 4 | meta);
            out.sideState = (short) (sideId << 4 | sideMeta);
            int c = LodColors.topColor(id, meta, biomeId);
            if (LodSampler.isTree(id) || LodSampler.isTree(sideId)) c = LodColors.desaturate(c, 0.12f);
            boolean snowyGrass = Block.snow != null && id == Block.snow.blockID && Block.blocksList[sideId] instanceof BlockGrass;
            int a = snowyGrass ? LodColors.snowySideColor() : LodColors.sideColor(sideId, sideMeta, biomeId);
            if (LodSampler.isTree(sideId)) a = LodColors.desaturate(a, 0.12f);
            out.color = LodStore.quantize(c);
            out.aux = LodStore.quantize(a);
            out.ground = (short) Math.min(h, gh);
            out.groundColor = out.ground < h && gc != 0 ? LodStore.quantize(gc) : 0;
            return;
        }
        // Forested cell: rasterize only the side*side block patch, then reduce via 2x2 upper median.
        CoarseScratch w = COARSE_SCRATCH.get();
        int count = side * side;
        java.util.Arrays.fill(w.tops, 0, count, 0L);
        boolean conifer = isConifer(biome), jungle = biome instanceof BiomeGenJungle;
        int firstX = Math.floorDiv(baseX, GRID) - 1, firstZ = Math.floorDiv(baseZ, GRID) - 1;
        int lastX = Math.floorDiv(baseX + side - 1, GRID) + 1, lastZ = Math.floorDiv(baseZ + side - 1, GRID) + 1;
        boolean anyTree = false;
        for (int gz = firstZ; gz <= lastZ; ++gz) {
            for (int gx = firstX; gx <= lastX; ++gx) {
                int h = hash(gx, gz);
                if ((h & 0xffff) >= threshold) continue;
                Crown shape = crown(h, conifer, jungle);
                int cx = jitteredCenter(gx, h >>> 16), cz = jitteredCenter(gz, h >>> 18);
                int radius = shape.radius, height = shape.height(h), extra = shape == Crown.GIANT_JUNGLE ? 1 : 0;
                int minX = Math.max(baseX, cx - radius), maxX = Math.min(baseX + side - 1, cx + radius + extra);
                int minZ = Math.max(baseZ, cz - radius), maxZ = Math.min(baseZ + side - 1, cz + radius + extra);
                if (minX > maxX || minZ > maxZ) continue;
                anyTree = true;
                for (int z = minZ; z <= maxZ; ++z) {
                    int row = (z - baseZ) * side;
                    for (int x = minX; x <= maxX; ++x) {
                        int idx = row + (x - baseX);
                        w.tops[idx] = merge(w.tops[idx], contribution(x, z, cx, cz, shape, height, conifer));
                    }
                }
            }
        }
        // Precompute bare-ground resolved values once.
        boolean snowOn = cold && snowId > 0;
        int bareH = snowOn ? groundH + 1 : groundH;
        int bareId = snowOn ? snowId : topId, bareMeta = snowOn ? 0 : (topMeta & 15);
        int bareSideId = topId, bareSideMeta = topMeta & 15;
        short bareTopState = (short) (bareId << 4 | bareMeta);
        short bareSideState = (short) (bareSideId << 4 | bareSideMeta);
        int bareColor = LodStore.quantize(LodColors.topColor(bareId, bareMeta, biomeId));
        boolean bareSnowyGrass = snowOn && Block.blocksList[bareSideId] instanceof BlockGrass;
        int bareAux = LodStore.quantize(bareSnowyGrass ? LodColors.snowySideColor() : LodColors.sideColor(bareSideId, bareSideMeta, biomeId));
        int snowColorQ = snowOn ? LodStore.quantize(LodColors.topColor(snowId, 0, biomeId)) : 0;
        if (!anyTree) {
            out.height = (short) bareH;
            out.topState = bareTopState;
            out.sideState = bareSideState;
            out.color = bareColor;
            out.aux = bareAux;
            out.ground = (short) groundH;
            out.groundColor = snowOn ? snowColorQ : 0;
            return;
        }
        int bareGroundColorQ = LodStore.quantize(LodColors.topColor(topId, topMeta & 15, biomeId));
        int leafDefaultMeta = jungle ? 3 : conifer ? 1 : 0;
        boolean mixedForest = biome instanceof BiomeGenForest && !jungle && !conifer;
        for (int z = 0; z < side; ++z) {
            int row = z * side;
            for (int x = 0; x < side; ++x) {
                int i = row + x;
                long offsets = w.tops[i];
                if (offsets == 0L) {
                    w.h[i] = (short) bareH;
                    w.topState[i] = bareTopState;
                    w.sideState[i] = bareSideState;
                    w.color[i] = bareColor;
                    w.aux[i] = bareAux;
                    w.ground[i] = (short) groundH;
                    w.groundColor[i] = snowOn ? snowColorQ : 0;
                    continue;
                }
                int canopy = groundH + (int) (offsets & 0xFFFF);
                int under = groundH + (int) (offsets >>> 32);
                int lm = mixedForest ? leafType(biome, baseX + x, baseZ + z) : leafDefaultMeta;
                int gh = groundH;
                int gb = topId, gm = topMeta & 15;
                if (under > groundH && under <= groundH + 3 && under < canopy - 4) {
                    gh = under; gb = leavesId; gm = lm;
                }
                int h = canopy, id = leavesId, meta = lm, sid = leavesId, smeta = lm;
                if (snowOn) {
                    gb = snowId; gm = 0;
                    sid = id; smeta = meta; id = snowId; meta = 0; h++;
                }
                w.h[i] = (short) h;
                w.topState[i] = (short) (id << 4 | meta);
                w.sideState[i] = (short) (sid << 4 | smeta);
                int c = LodColors.topColor(id, meta, biomeId);
                if (LodSampler.isTree(id) || LodSampler.isTree(sid)) c = LodColors.desaturate(c, 0.12f);
                int a = LodColors.sideColor(sid, smeta, biomeId);
                if (LodSampler.isTree(sid)) a = LodColors.desaturate(a, 0.12f);
                w.color[i] = LodStore.quantize(c);
                w.aux[i] = LodStore.quantize(a);
                w.ground[i] = (short) Math.min(h, gh);
                if (gh < h) {
                    int gc = gb == snowId ? snowColorQ
                            : (gb == topId && gm == (topMeta & 15)) ? bareGroundColorQ
                            : LodStore.quantize(LodColors.topColor(gb, gm, biomeId));
                    w.groundColor[i] = gc;
                } else {
                    w.groundColor[i] = 0;
                }
            }
        }
        // In-place 2x2 upper-median pyramid reduction down to 1x1 (exact match to LodStore.reducePyramid).
        int pn = side;
        while (pn > 1) {
            int n = pn >> 1;
            for (int j = 0; j < n; ++j) {
                for (int i = 0; i < n; ++i) {
                    int cnt = 0;
                    for (int dj = 0; dj < 2; ++dj) {
                        for (int di = 0; di < 2; ++di) {
                            int k = (j * 2 + dj) * pn + (i * 2 + di);
                            int hv = w.h[k];
                            if (hv <= 0) continue;
                            w.hs[cnt] = hv;
                            w.ks[cnt] = k;
                            w.gs[cnt] = w.ground[k];
                            w.gks[cnt] = k;
                            cnt++;
                        }
                    }
                    int dst = j * n + i;
                    int sel = upperMedian4(w.hs, cnt);
                    short nh = (short) w.hs[sel];
                    int best = w.ks[sel];
                    short nt = commonState4(w.topState, w.ks, cnt, best);
                    short ns = commonState4(w.sideState, w.ks, cnt, best);
                    int nc = averageMaterial4(w.color, w.topState, w.ks, cnt, nt);
                    int na = averageMaterial4(w.aux, w.topState, w.ks, cnt, nt);
                    int gsel = upperMedian4(w.gs, cnt);
                    int ng = Math.min(nh, w.gs[gsel]);
                    int ngc = ng < nh ? w.groundColor[w.gks[gsel]] : 0;
                    w.h[dst] = nh;
                    w.topState[dst] = nt;
                    w.sideState[dst] = ns;
                    w.color[dst] = nc;
                    w.aux[dst] = na;
                    w.ground[dst] = (short) ng;
                    w.groundColor[dst] = ngc;
                }
            }
            pn = n;
        }
        out.height = w.h[0];
        out.topState = w.topState[0];
        out.sideState = w.sideState[0];
        out.color = w.color[0];
        out.aux = w.aux[0];
        out.ground = w.ground[0];
        out.groundColor = w.groundColor[0];
    }

    private static int upperMedian4(int[] hs, int n) {
        int first = 0;
        for (int i = 1; i < n; i++) if (hs[i] > hs[first]) first = i;
        if (n < 3) return first;
        int second = -1;
        for (int i = 0; i < n; i++) if (i != first && (second < 0 || hs[i] > hs[second])) second = i;
        return second;
    }

    private static short commonState4(short[] states, int[] ks, int n, int preferred) {
        short best = states[preferred];
        int bestCount = 0;
        for (int a = 0; a < n; a++) if (states[ks[a]] == best) bestCount++;
        boolean water = LodColors.isWaterState(best & 0xFFFF);
        for (int a = 0; a < n; a++) {
            short v = states[ks[a]];
            if (v == best || LodColors.isWaterState(v & 0xFFFF) != water) continue;
            int c = 0;
            for (int b = 0; b < n; b++) if (states[ks[b]] == v) c++;
            if (c > bestCount) { best = v; bestCount = c; }
        }
        return best;
    }

    private static int averageMaterial4(int[] colors, short[] states, int[] indices, int count, short state) {
        int r = 0, g = 0, b = 0, a = 0, n = 0;
        for (int i = 0; i < count; ++i) {
            int k = indices[i];
            if (states[k] != state) continue;
            int c = colors[k];
            r += c >> 16 & 255; g += c >> 8 & 255; b += c & 255; a += c >>> 24;
            ++n;
        }
        return n == 0 ? 0 : LodStore.quantize((a / n) << 24 | (r / n) << 16 | (g / n) << 8 | b / n);
    }
}

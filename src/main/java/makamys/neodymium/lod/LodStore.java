/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import static makamys.neodymium.lod.LodMath.*;

/**
 * All LOD tiles currently in memory, plus the region bookkeeping used for disk persistence. Client thread
 * only.
 */
public final class LodStore {
    private static final int NEIGHBOR_BATCH_LIMIT = 64;
    private final ArrayList<LodTile> pendingNeighborInvalidations = new ArrayList<>(NEIGHBOR_BATCH_LIMIT);
    private boolean batchingNeighborInvalidations;
    long neighborInvalidationSignals, neighborInvalidationPasses;
    public static final int REGION_LOADING = 0;
    public static final int REGION_LOADED = 1;

    public static final class Region {
        public final long key;
        public final int level, rx, rz;
        public int state = REGION_LOADING;
        public boolean dirty;
        public long lastUsedMs;
        public final List<LodTile> tiles = new ArrayList<>();

        Region(long key) {
            this.key = key;
            this.level = keyLevel(key);
            this.rx = keyX(key);
            this.rz = keyZ(key);
        }
    }

    // These lookups run for every neighboring mesher cell. Primitive keys avoid
    // allocating a boxed coordinate on each of millions of height queries.
    public final LodLongMap<LodTile> tiles = new LodLongMap<>();
    public final LodLongMap<Region> regions = new LodLongMap<>();
    /** Called when a region is created and needs to be loaded from disk (or marked loaded). */
    private final Consumer<Region> regionLoader;
    private final boolean flatFallback;
    private final boolean clipWorld;
    int maxLevel = PRESET_MAX_LEVEL;

    // Scratch for sample pyramids (levels 0..4)
    private final short[][] pyrH = new short[5][];
    private final int[][] pyrC = new int[5][];
    private final int[][] pyrA = new int[5][];
    private final short[][] pyrT = new short[5][];
    private final short[][] pyrS = new short[5][];
    private final short[][] pyrG = new short[5][];
    private final int[][] pyrGC = new int[5][];
    private final long[][] pyrDetached = new long[5][];
    /** Trunk flags per pyramid cell (levels 0 and 1). */
    private final byte[][] pyrK = new byte[5][];

    public LodStore(Consumer<Region> regionLoader, boolean flatFallback) {
        this(regionLoader,flatFallback,false);
    }

    LodStore(Consumer<Region> regionLoader, boolean flatFallback, boolean clipWorld) {
        this.regionLoader = regionLoader;
        this.flatFallback = flatFallback;
        this.clipWorld = clipWorld;
        for (int l = 0; l <= 4; l++) {
            int n = 16 >> l;
            pyrH[l] = new short[n * n];
            pyrC[l] = new int[n * n];
            pyrA[l] = new int[n * n];
            pyrT[l] = new short[n * n];
            pyrS[l] = new short[n * n];
            pyrG[l] = new short[n * n];
            pyrGC[l] = new int[n * n];
            pyrDetached[l] = new long[n * n];
            pyrK[l] = new byte[n * n];
        }
    }

    public LodTile get(int level, int tx, int tz) {
        return tiles.get(tileKey(level, tx, tz));
    }

    public LodTile getOrCreate(int level, int tx, int tz, long now) {
        long key = tileKey(level, tx, tz);
        LodTile t = tiles.get(key);
        if (t == null) {
            t = new LodTile(level, tx, tz);
            initializeWorldEdge(t);
            tiles.put(key, t);
            Region r = regionFor(level, tx, tz);
            r.tiles.add(t);
        }
        t.lastUsedMs = now;
        return t;
    }

    private void initializeWorldEdge(LodTile tile) {
        int size=tileSizeBlocks(tile.level);
        tile.worldEdge=clipWorld&&LodWorldBounds.needsClipping(tile.tx*size,tile.tz*size,size);
        if(!tile.worldEdge)return;
        for(int i=0;i<CELL_COUNT;++i)
            if(LodWorldBounds.isOuterCell(tile.level,tile.tx,tile.tz,i))
                tile.setCell(i,0,0,0,0,0,(byte)(LodTile.KNOWN|LodTile.CENTER));
    }

    /**
     * Fills the unknown cells of a new tile from its parent (each parent cell covers 2x2 cells), so a tile
     * that just came into view looks at least as good as the coarser one it replaces. Samples refine it.
     */
    public boolean seedFromParent(LodTile t, long now) {
        if (t.level >= MAX_LEVEL)
            return false;
        LodTile p = tiles.get(tileKey(t.level + 1, t.tx >> 1, t.tz >> 1));
        if (p == null || p.known == 0)
            return false;
        int oi = (t.tx & 1) * (CELLS / 2), oj = (t.tz & 1) * (CELLS / 2);
        int changed = 0;
        for (int j = 0; j < CELLS; j++) {
            for (int i = 0; i < CELLS; i++) {
                int ci = j * CELLS + i;
                if ((t.flags[ci] & LodTile.KNOWN) != 0)
                    continue;
                int pi = (oj + j / 2) * CELLS + oi + i / 2;
                if ((p.flags[pi] & LodTile.KNOWN) == 0)
                    continue;
                t.setCell(ci, p.height[pi], p.color[pi], p.aux[pi], p.topState[pi], p.sideStateAt(pi), LodTile.KNOWN);
                t.setGround(ci, p.groundAt(pi), p.groundColorAt(pi));
                t.setDetached(ci,p.detachedAt(pi));
                // As good as the parent cell: an exact parent cell is about a stride-2 fill here; a smeared
                // parent value (stride s up there) is a stride-2s one, so finer fills still replace it.
                int ps = p.provStrideAt(pi);
                t.setProvStride(ci, (byte) ((p.flags[pi] & LodTile.CENTER) != 0 ? LodTile.STRIDE_FROM_PARENT
                        : ps == 0 ? 126 : Math.min(126, ps * 2)));
                changed++;
            }
        }
        if (changed > 0)
            markChanged(t, true, now);
        return changed > 0;
    }

    public Region regionFor(int level, int tx, int tz) {
        long rk = regionKeyOf(level, tx, tz);
        Region r = regions.get(rk);
        if (r == null) {
            r = new Region(rk);
            regions.put(rk, r);
            regionLoader.accept(r);
        }
        return r;
    }

    /**
     * Applies a resolved sample to all tiles of levels {@code >= minLevel}.
     * <p>
     * Besides the cells the sample covers exactly, it provisionally fills the not-yet-sampled cells of the
     * grid block it represents (see {@link #strideOf}), so tiles look complete after a few samples and are
     * refined as finer samples arrive.
     *
     * @param colors ARGB top color per block column (index {@code z << 4 | x})
     * @param aux    ARGB side color (water: lit sea floor) per block column
     * @param top    top block state per column, {@code side} side block state
     */
    public void applySample(LodSample s, int[] colors, int[] aux, short[] top, short[] side, short[] ground, int[] groundColor,
                            int minLevel, long now) {
        applySample(s,colors,aux,top,side,ground,groundColor,minLevel,now,false);
    }

    void applySample(LodSample s,int[] colors,int[] aux,short[] top,short[] side,short[] ground,int[] groundColor,
                     int minLevel,long now,boolean uniform){
        applySample(s,colors,aux,top,side,ground,groundColor,minLevel,now,uniform,false);
    }

    void applySample(LodSample s,int[] colors,int[] aux,short[] top,short[] side,short[] ground,int[] groundColor,
                     int minLevel,long now,boolean uniform,boolean quadrants){
        if(clipWorld&&!LodWorldBounds.insideChunk(s.chunkX,s.chunkZ))return;
        reduceInput(s,colors,aux,top,side,ground,groundColor,minLevel,uniform,quadrants);
        applyPyramid(s,minLevel,now);
    }

    void reduceInput(LodSample s,int[] colors,int[] aux,short[] top,short[] side,short[] ground,int[] groundColor,
                     int minLevel,boolean uniform,boolean quadrants){
        if(uniform&&minLevel>=4){
            boolean known=s.height[0]>0;
            pyrH[4][0]=known?s.height[0]:0;pyrC[4][0]=known?quantize(colors[0]):0;pyrA[4][0]=known?quantize(aux[0]):0;
            pyrT[4][0]=known?top[0]:0;pyrS[4][0]=known?side[0]:0;pyrG[4][0]=known?(short)Math.min(s.height[0],ground[0]):0;
            pyrGC[4][0]=known&&pyrG[4][0]<s.height[0]&&groundColor[0]!=0?quantize(groundColor[0]):0;pyrDetached[4][0]=0;pyrK[4][0]=0;
        }else if(quadrants&&minLevel>=3){
            // Identical 8x8 inputs reduce to the same quantized state. Do
            // not approximate across quadrants: use the ordinary last pass.
            for(int k=0;k<4;k++){
                int i=(k&1)*8+(k>>1)*128;
                boolean known=s.height[i]>0;
                pyrH[3][k]=known?s.height[i]:0;
                pyrC[3][k]=known?quantize(colors[i]):0;pyrA[3][k]=known?quantize(aux[i]):0;
                pyrT[3][k]=known?top[i]:0;pyrS[3][k]=known?side[i]:0;
                pyrG[3][k]=known?(short)Math.min(s.height[i],ground[i]):0;
                pyrGC[3][k]=known&&pyrG[3][k]<s.height[i]&&groundColor[i]!=0?quantize(groundColor[i]):0;
                pyrDetached[3][k]=0;pyrK[3][k]=0;
            }
            reducePyramid(4);
        }else buildPyramid(s, colors, aux, top, side, ground, groundColor);
    }

    // Dense contact layout is planar for bulk array copies. Each plane
    // packs 1+4+16+64+256 cells from L4 down to L0. The short sparse
    // worker format stays unchanged. The source sample remains attached
    // for vegetation and authoritative replacement checks.
    private void denseReduction(LodSparseReduction.Result p,boolean publish){
        int count=p.trunks.length,at=0;
        for(int l=4;l>=0;--l){
            int n=pyrH[l].length;
            move(pyrH[l],p.states,at,n,publish);
            move(pyrT[l],p.states,count+at,n,publish);
            move(pyrS[l],p.states,count*2+at,n,publish);
            move(pyrG[l],p.states,count*3+at,n,publish);
            move(pyrC[l],p.colors,at,n,publish);
            move(pyrA[l],p.colors,count+at,n,publish);
            move(pyrGC[l],p.colors,count*2+at,n,publish);
            move(pyrK[l],p.trunks,at,n,publish);
            move(pyrDetached[l],p.detached,at,n,publish);
            at+=n;
        }
    }
    private static void move(Object plane,Object packet,int at,int n,boolean publish){
        if(publish)System.arraycopy(packet,at,plane,0,n);
        else System.arraycopy(plane,0,packet,at,n);
    }

    void copyReduction(LodSparseReduction.Result p){
        if(p.level==0){denseReduction(p,false);return;}
        for(int l=p.level;l<=4;l++)for(int k=0;k<pyrH[l].length;k++){
            int i=l==4?0:k+1;
            p.states[4*i]=pyrH[l][k];p.states[4*i+1]=pyrT[l][k];
            p.states[4*i+2]=pyrS[l][k];p.states[4*i+3]=pyrG[l][k];
            p.colors[3*i]=pyrC[l][k];p.colors[3*i+1]=pyrA[l][k];p.colors[3*i+2]=pyrGC[l][k];
            p.detached[i]=pyrDetached[l][k];
        }
    }

    boolean applyReduction(LodSample s,int minLevel,long now,LodSparseReduction.Result p){
        if(!p.valid(s,minLevel))return false;
        if(p.level==0){
            if(!clipWorld||LodWorldBounds.insideChunk(s.chunkX,s.chunkZ)){
                denseReduction(p,true);
                applyPyramid(s,minLevel,now);
            }
            return true;
        }
        if(clipWorld&&!LodWorldBounds.insideChunk(s.chunkX,s.chunkZ))return true;
        for(int l=p.level;l<=4;l++)for(int k=0;k<pyrH[l].length;k++){
            int i=l==4?0:k+1;
            pyrH[l][k]=p.states[4*i];pyrT[l][k]=p.states[4*i+1];
            pyrS[l][k]=p.states[4*i+2];pyrG[l][k]=p.states[4*i+3];
            pyrC[l][k]=p.colors[3*i];pyrA[l][k]=p.colors[3*i+1];pyrGC[l][k]=p.colors[3*i+2];
            // Trunk boxes survive only through L1.
            pyrDetached[l][k]=p.detached[i];pyrK[l][k]=0;
        }
        applyPyramid(s,minLevel,now);
        return true;
    }

    boolean applyTileBatch(LodTileBatch.Result r, long now) {
        if (r.colorVersion != LodColors.version) return false;
        LodTile t = get(r.level, r.tx, r.tz);
        if (t == null || t.worldEdge) return false;
        int changed = 0, edgeChanged = 0;
        for (int n = 0; n < r.count; ++n) {
            int ci = r.cellIdx[n] & 255;
            if ((t.flags[ci] & LodTile.CENTER) != 0) continue;
            t.setCell(ci, r.height[n], r.color[n], r.aux[n], r.topState[n], r.sideState[n],
                    (byte) (LodTile.KNOWN | LodTile.CENTER));
            t.setGround(ci, r.ground[n], r.groundColor[n]);
            t.setDetached(ci, 0L);
            t.setProvStride(ci, (byte) 0);
            changed++;
            if (isEdge(ci)) edgeChanged++;
        }
        if (changed > 0) markChanged(t, edgeChanged > 0, now);
        return changed > 0;
    }

    private void applyPyramid(LodSample s,int minLevel,long now){
        int cx = s.chunkX, cz = s.chunkZ;
        int h4 = pyrH[4][0], c4 = pyrC[4][0];
        boolean hasSurface = h4 > 0 || pyrDetached[4][0] != 0;
        int maxLevel = flatFallback ? FlatLodProfile.MAX_DETAIL_LEVEL : this.maxLevel;
        for (int level = Math.max(0, minLevel); level <= maxLevel; level++) {
            int tx = cx >> level, tz = cz >> level;
            LodTile t = getOrCreate(level, tx, tz, now);
            int changedCells = 0, edgeCells = 0;
            if(level==0 && s.vegetation!=null && !s.vegetation.same(t.vegetation)){
                t.vegetation=s.vegetation;++changedCells;++edgeCells;
            }
            if (level <= 4) {
                int n = 16 >> level;            // cells per chunk side
                int chunks = 1 << level;        // chunks per tile side
                int a = cx - (tx << level), b = cz - (tz << level);
                short[] ph = pyrH[level];
                int[] pc = pyrC[level];
                for (int j = 0; j < n; j++) {
                    for (int i = 0; i < n; i++) {
                        int k = j * n + i;
                        if (ph[k] <= 0 && pyrDetached[level][k] == 0 && s.vegetation == null && !flatFallback)
                            continue;
                        int ci = (b * n + j) * CELLS + (a * n + i);
                        if (writeExact(t, ci, level, j * n + i, (byte) 0)) {
                            changedCells++;
                            if (isEdge(ci)) edgeCells++;
                        }
                    }
                }
                int stride = strideOf(a, b, chunks);
                if (!flatFallback && h4 > 0 && stride > 1) {
                    for (int bb = b; bb < Math.min(chunks, b + stride); bb++) {
                        for (int aa = a; aa < Math.min(chunks, a + stride); aa++) {
                            if (aa == a && bb == b)
                                continue;
                            for (int j = 0; j < n; j++) {
                                for (int i = 0; i < n; i++) {
                                    int ci = (bb * n + j) * CELLS + (aa * n + i);
                                    if (writeProvisional(t, ci, 4, 0, stride, 0)) {
                                        changedCells++;
                                        if (isEdge(ci)) edgeCells++;
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                if (!hasSurface)
                    continue;
                int sub = level - 4;
                int cj = (cz >> sub) & 15, cI = (cx >> sub) & 15;
                int ci = cj * CELLS + cI;
                int mask = (1 << sub) - 1;
                int offset = coarseSampleOffset(level), oldOffset = 1 << (sub - 1);
                boolean clipped = t.worldEdge&&LodWorldBounds.clippedRepresentative(level,tx,tz,ci);
                boolean center = clipped ? cx==LodWorldBounds.representative(level,tx,cI)
                        && cz==LodWorldBounds.representative(level,tz,cj) : (cx & mask)==offset && (cz & mask)==offset;
                boolean legacy = !clipped && !center && (t.flags[ci] & LodTile.LEGACY_CENTER) != 0
                        && (cx & mask) == oldOffset && (cz & mask) == oldOffset;
                if (center || legacy) {
                    byte representative=legacy?LodTile.LEGACY_CENTER:clipped?LodTile.CLIPPED_CENTER:0;
                    if (writeExact(t, ci, 4, 0, representative)) {
                        changedCells++;
                        if (isEdge(ci)) edgeCells++;
                    }
                    int stride = strideOf(cI, cj, CELLS);
                    for (int j = cj; j < Math.min(CELLS, cj + stride); j++) {
                        for (int i = cI; i < Math.min(CELLS, cI + stride); i++) {
                            int k = j * CELLS + i;
                            if (k != ci && h4 > 0 && writeProvisional(t, k, 4, 0, stride, 0)) {
                                changedCells++;
                                if (isEdge(k)) edgeCells++;
                            }
                        }
                    }
                } else if (writeProvisional(t, ci, 4, 0, 1, pyrDetached[4][0])) {
                    changedCells++;
                    if (isEdge(ci)) edgeCells++;
                }
            }
            if (changedCells > 0){
                markChanged(t, edgeCells > 0, now);
                if(level==3)t.noteRefinement(s.source,s.minLevel,now);
                if(LodAimTrace.active!=null)LodAimTrace.active.sampledWrite(t,s);
            }
        }
    }

    /**
     * The sampling grid: position (a, b) of a {@code max x max} grid belongs to the coarsest power-of-two
     * grid that contains it. (0, 0) represents the whole grid, (max/2, 0) etc. a quarter, and so on. Data
     * is requested coarse grids first.
     */
    public static int strideOf(int a, int b, int max) {
        if (a == 0 && b == 0)
            return max;
        return Math.min(max, Integer.lowestOneBit(a | b));
    }

    /** Writes pyramid entry {@code k} of level {@code pl} as exact data of cell {@code ci}. */
    private boolean writeExact(LodTile t, int ci, int pl, int k, byte representative) {
        byte f = (byte) (LodTile.KNOWN | LodTile.CENTER | pyrK[pl][k] | representative);
        int h = pyrH[pl][k], c = pyrC[pl][k], a = pyrA[pl][k];
        if (t.flags[ci] == f && t.height[ci] == h && t.color[ci] == c && t.aux[ci] == a
                && t.topState[ci] == pyrT[pl][k] && t.sideStateAt(ci) == pyrS[pl][k]
                && t.groundAt(ci) == pyrG[pl][k] && t.groundColorAt(ci) == pyrGC[pl][k]
                && t.detachedAt(ci) == pyrDetached[pl][k])
            return false;
        t.setCell(ci, h, c, a, pyrT[pl][k], pyrS[pl][k], f);
        t.setGround(ci, pyrG[pl][k], pyrGC[pl][k]);
        t.setDetached(ci,pyrDetached[pl][k]);
        t.setProvStride(ci, (byte) 0);
        return true;
    }

    private boolean writeProvisional(LodTile t, int ci, int pl, int k, int stride, long detached) {
        byte f = t.flags[ci];
        if ((f & LodTile.CENTER) != 0)
            return false;
        if ((f & LodTile.KNOWN) != 0) {
            int ps = t.provStrideAt(ci);
            int existing = ps == 0 ? 127 : ps;
            if (stride >= existing)
                return false;
        }
        t.setCell(ci, pyrH[pl][k], pyrC[pl][k], pyrA[pl][k], pyrT[pl][k], pyrS[pl][k], LodTile.KNOWN);
        t.setGround(ci, pyrG[pl][k], pyrGC[pl][k]);
        t.setDetached(ci,detached);
        t.setProvStride(ci, (byte) Math.min(126, stride));
        return true;
    }

    private static boolean isEdge(int ci) {
        int i = ci & 15, j = ci >> 4;
        return i == 0 || j == 0 || i == 15 || j == 15;
    }

    void markChanged(LodTile t, boolean edgeChanged, long now) {
        t.dataVersion++;
        t.meshInputVersion++;
        t.lastUsedMs = now;
        Region r = regions.get(regionKeyOf(t.level, t.tx, t.tz));
        if (r != null) {
            r.dirty = true;
            r.lastUsedMs = now;
        }
        if (edgeChanged)
            bumpNeighbors(t);
    }

    void beginNeighborBatch() {
        batchingNeighborInvalidations = true;
    }

    void endNeighborBatch() {
        batchingNeighborInvalidations = false;
        flushNeighborInvalidations();
    }

    private void flushNeighborInvalidations() {
        for (LodTile tile : pendingNeighborInvalidations) {
            tile.neighborInvalidationQueued = false;
            invalidateNeighborMeshes(tile);
        }
        pendingNeighborInvalidations.clear();
    }

    /** Applies edge changes before the next mesh snapshot or upload. */
    void bumpNeighbors(LodTile t) {
        ++neighborInvalidationSignals;
        if (!batchingNeighborInvalidations) {
            invalidateNeighborMeshes(t);
        } else if (!t.neighborInvalidationQueued) {
            t.neighborInvalidationQueued = true;
            pendingNeighborInvalidations.add(t);
            if (pendingNeighborInvalidations.size() == NEIGHBOR_BATCH_LIMIT) flushNeighborInvalidations();
        }
    }

    private void invalidateNeighborMeshes(LodTile t) {
        ++neighborInvalidationPasses;
        int L = t.level;
        bump(L, t.tx - 1, t.tz);
        bump(L, t.tx + 1, t.tz);
        bump(L, t.tx, t.tz - 1);
        bump(L, t.tx, t.tz + 1);
        if(L>=4){ // coarse relief filtering also reads diagonally across tile corners
            bump(L,t.tx-1,t.tz-1);bump(L,t.tx+1,t.tz-1);
            bump(L,t.tx-1,t.tz+1);bump(L,t.tx+1,t.tz+1);
        }
        if (L < MAX_LEVEL) {
            bump(L + 1, (t.tx - 1) >> 1, t.tz >> 1);
            bump(L + 1, (t.tx + 1) >> 1, t.tz >> 1);
            bump(L + 1, t.tx >> 1, (t.tz - 1) >> 1);
            bump(L + 1, t.tx >> 1, (t.tz + 1) >> 1);
        }
        if (L > 0) {
            int fx = t.tx * 2, fz = t.tz * 2;
            for (int k = 0; k < 2; k++) {
                bump(L - 1, fx - 1, fz + k);
                bump(L - 1, fx + 2, fz + k);
                bump(L - 1, fx + k, fz - 1);
                bump(L - 1, fx + k, fz + 2);
            }
        }
    }

    /**
     * Height of the terrain at cell (gx, gz) of the global cell grid of the given level, using the best
     * data available: the same level, a coarser level, or the lowest of the finer cells. -1 if unknown.
     */
    public float heightAt(int level, int gx, int gz) {
        LodTile t = tiles.get(tileKey(level, gx >> 4, gz >> 4));
        if (t != null) {
            int ci = (gz & 15) * CELLS + (gx & 15);
            if ((t.flags[ci] & LodTile.KNOWN) != 0)
                return t.height[ci]+LodColors.surfaceOffset(t.topState[ci]&0xFFFF);
        }
        for (int up = 1; up <= 3 && level + up <= MAX_LEVEL; up++) {
            int cx = gx >> up, cz = gz >> up;
            LodTile c = tiles.get(tileKey(level + up, cx >> 4, cz >> 4));
            if (c != null) {
                int ci = (cz & 15) * CELLS + (cx & 15);
                if ((c.flags[ci] & LodTile.KNOWN) != 0)
                    return c.height[ci]+LodColors.surfaceOffset(c.topState[ci]&0xFFFF);
            }
        }
        if (level > 0) {
            int fx = gx * 2, fz = gz * 2;
            LodTile f = tiles.get(tileKey(level - 1, fx >> 4, fz >> 4));
            if (f != null) {
                float min = Float.MAX_VALUE;
                for (int b = 0; b < 2; b++) {
                    for (int a = 0; a < 2; a++) {
                        int ci = ((fz + b) & 15) * CELLS + ((fx + a) & 15);
                        if ((f.flags[ci] & LodTile.KNOWN) != 0)
                            min = Math.min(min, f.height[ci]+LodColors.surfaceOffset(f.topState[ci]&0xFFFF));
                    }
                }
                if (min != Float.MAX_VALUE)
                    return min;
            }
        }
        return -1;
    }

    // Zoom's active foreground can be invalidated repeatedly by the
    // *opposite* edge of an adjoining tile. Remember only the small
    // immutable edge snapshot already taken for the submitted mesh.
    // A whole-data change, forced revision, alternate owner or a single
    // differing height can never be waived. The same-level, ancestor
    // and finer fallback lookups all go through heightAt as in gatherEdges.
    private record Rim(LodTile owner,int source,int revision,float[][] edges){
        boolean matches(LodStore store){
            int level=owner.level,x=owner.tx*16,z=owner.tz*16;
            for(int i=0;i<16;i++){
                if(edges[0][i]!=store.heightAt(level,x-1,z+i)
                        ||edges[1][i]!=store.heightAt(level,x+16,z+i)
                        ||edges[2][i]!=store.heightAt(level,x+i,z-1)
                        ||edges[3][i]!=store.heightAt(level,x+i,z+16))return false;
            }
            return true;
        }
    }

    private LodLongMap<Rim> rims;
    private long rimBudget;
    long rimChecks,sameRims,rimNanos;

    void beginRims(long nanos){rimBudget=nanos;}
    void forgetRims(){
        rimBudget=0;
        if(rims!=null)rims.clear();
    }

    void rememberRim(LodTile t,LodMesher.Input in){
        // L4+ coarse relief reads extra cells. Physical water at L0
        // reads neighbor beds as well as surface heights. Never infer
        // that these additional dependencies have stayed unchanged.
        if(!in.captureSides||!in.complete||in.flatTerrain||in.key!=t.key
                ||in.sourceVersion!=t.dataVersion||in.version!=t.meshInputVersion
                ||!(t.level==3&&in.waveEdges||t.level==0&&t.waterCells==0))return;
        if(rims==null)rims=new LodLongMap<>();
        if(rims.size()<1536||rims.containsKey(t.key))
            rims.put(t.key,new Rim(t,in.sourceVersion,in.version,in.edges));
    }

    private boolean unchangedRim(LodTile t){
        if(rimBudget<=0||rims==null||t.level!=0&&t.level!=3)return false;
        Rim rim=rims.get(t.key);
        if(rim==null||rim.owner!=t||rim.revision!=t.meshInputVersion
                ||rim.source!=t.dataVersion)return false;
        long start=System.nanoTime();
        boolean same=rim.matches(this);
        long elapsed=System.nanoTime()-start;
        rimBudget-=elapsed;rimNanos+=elapsed;++rimChecks;
        if(same)++sameRims;
        return same;
    }

    private void bump(int level, int tx, int tz) {
        LodTile n = tiles.get(tileKey(level, tx, tz));
        if (n != null&&!unchangedRim(n))
            n.meshInputVersion++;
    }

    /**
     * Reduces the 16x16 sample to levels 0..4 (16x16, 8x8, 4x4, 2x2, 1x1). Height 0 = unknown. Colors are
     * averaged; the block states come from the highest child (what you'd see from afar).
     */
    private void buildPyramid(LodSample s, int[] colors, int[] aux, short[] top, short[] side, short[] ground, int[] groundColor) {
        boolean uniform=true;
        for (int i = 0; i < 256; i++) {
            pyrG[0][i] = ground[i];
            pyrGC[0][i] = groundColor[i] != 0 ? quantize(groundColor[i]) : 0;
            pyrDetached[0][i] = s.detached[i];
            pyrH[0][i] = s.height[i];
            pyrC[0][i] = quantize(colors[i]);
            pyrA[0][i] = quantize(aux[i]);
            pyrT[0][i] = top[i];
            pyrS[0][i] = side[i];
            pyrK[0][i] = s.trunk[i] != 0 ? LodTile.TRUNK : 0;
            if(i>0&&uniform)uniform=pyrH[0][i]==pyrH[0][0]&&pyrC[0][i]==pyrC[0][0]
                    &&pyrA[0][i]==pyrA[0][0]&&pyrT[0][i]==pyrT[0][0]&&pyrS[0][i]==pyrS[0][0]
                    &&pyrG[0][i]==pyrG[0][0]&&pyrGC[0][i]==pyrGC[0][0]
                    &&pyrDetached[0][i]==pyrDetached[0][0]&&pyrK[0][i]==pyrK[0][0];
        }
        // Most distant ocean/plain samples are uniform. Their reduction is
        // identical at every level; skip 85 repeated median/material reductions.
        // Restrict this shortcut to a single opaque/water layer without trunks.
        if(uniform&&pyrH[0][0]>0&&pyrK[0][0]==0&&pyrDetached[0][0]==0
                &&pyrG[0][0]==pyrH[0][0]&&pyrGC[0][0]==0){
            for(int l=1;l<=4;++l){
                Arrays.fill(pyrH[l],pyrH[0][0]);Arrays.fill(pyrC[l],pyrC[0][0]);Arrays.fill(pyrA[l],pyrA[0][0]);
                Arrays.fill(pyrT[l],pyrT[0][0]);Arrays.fill(pyrS[l],pyrS[0][0]);
                Arrays.fill(pyrG[l],pyrG[0][0]);Arrays.fill(pyrGC[l],0);Arrays.fill(pyrDetached[l],0L);Arrays.fill(pyrK[l],(byte)0);
            }
            return;
        }
        // Trunks survive one reduction: a 2x2 cell with a trunk shows a 1-block trunk, or a full-width one
        // if most of it is trunk (the 2x2 trunks of huge jungle trees).
        for (int j = 0; j < 8; j++) {
            for (int i = 0; i < 8; i++) {
                int x0 = 2, x1 = -1, z0 = 2, z1 = -1;
                for (int dj = 0; dj < 2; dj++) {
                    for (int di = 0; di < 2; di++) {
                        if (pyrK[0][(j * 2 + dj) * 16 + i * 2 + di] != 0) {
                            x0 = Math.min(x0, di);
                            x1 = Math.max(x1, di);
                            z0 = Math.min(z0, dj);
                            z1 = Math.max(z1, dj);
                        }
                    }
                }
                pyrK[1][j * 8 + i] = (byte) (x1 < 0 ? 0
                        : LodTile.TRUNK | (x0 | x1 << 1 | z0 << 2 | z1 << 3) << LodTile.TRUNK_BOX_SHIFT);
            }
        }
        reducePyramid(1);
    }

    private void reducePyramid(int first){
        for(int l=first;l<=4;l++){
            int n = 16 >> l, pn = n << 1;
            short[] ph = pyrH[l - 1], h = pyrH[l];
            int[] pc = pyrC[l - 1], c = pyrC[l], pa = pyrA[l - 1], a = pyrA[l];
            for (int j = 0; j < n; j++) {
                for (int i = 0; i < n; i++) {
                    int cnt = 0, detachedCount = 0, best;
                    int[] hs = scratchH, ks = scratchK;
                    for (int dj = 0; dj < 2; dj++) {
                        for (int di = 0; di < 2; di++) {
                            int k = (j * 2 + dj) * pn + (i * 2 + di);
                            long detached = pyrDetached[l - 1][k];
                            if (detached != 0) {
                                detachedHeights[detachedCount] = DetachedSurface.top(detached);
                                detachedChildren[detachedCount++] = detached;
                            }
                            int hv = ph[k];
                            if (hv <= 0)
                                continue;
                            hs[cnt] = hv;
                            ks[cnt] = k;
                            cnt++;
                        }
                    }
                    int k = j * n + i;
                    // Retain single blocks at 2×2 detail. Beyond that, require support from at
                    // least half the child cells so a lone block cannot fill a distant cell.
                    pyrDetached[l][k] = detachedCount < (l == 1 ? 1 : 2) ? 0
                            : detachedChildren[upperMedian(detachedHeights, detachedCount)];
                    if (cnt == 0) {
                        h[k] = 0;
                        c[k] = 0;
                        a[k] = 0;
                        pyrT[l][k] = 0;
                        pyrS[l][k] = 0;
                        pyrG[l][k] = 0;
                        pyrGC[l][k] = 0;
                    } else {
                        // Upper median of the children: a cell is only raised (e.g. by tree crowns) if at
                        // least half of it is, like the real terrain looks from afar. The blocks come from that child.
                        int sel = upperMedian(hs, cnt);
                        h[k] = (short) hs[sel];
                        best = ks[sel];
                        // Block types: the most common among the children (ties: the selected one), so
                        // e.g. the log tip of a conifer doesn't make a whole coarse cell look like wood.
                        pyrT[l][k] = commonState(pyrT[l - 1], ks, cnt, best);
                        pyrS[l][k] = commonState(pyrS[l - 1], ks, cnt, best);
                        // Snow/ice/land must not tint a neighboring water cell (or vice versa).
                        // Average appearance only from the material that this cell represents.
                        c[k]=averageMaterial(pc,pyrT[l-1],ks,cnt,pyrT[l][k]);
                        // Water's side state carries its floor material. Average only
                        // that material so sand doesn't turn into a muddy dirt mixture.
                        a[k]=LodColors.isWaterState(pyrT[l][k]&65535)
                                ?averageMaterial(pa,pyrS[l-1],ks,cnt,pyrS[l][k])
                                :averageMaterial(pa,pyrT[l-1],ks,cnt,pyrT[l][k]);
                        reduceGround(l, i, j, n, pn, h[k]);
                    }
                }
            }
        }
    }

    private final int[] scratchH = new int[4], scratchK = new int[4];
    private final int[] detachedHeights = new int[4];
    private final long[] detachedChildren = new long[4];

    private static int averageMaterial(int[] colors,short[] states,int[] indices,int count,short state) {
        int r=0,g=0,b=0,a=0,n=0;
        for(int i=0;i<count;++i) {
            int k=indices[i];if(states[k]!=state)continue;
            int c=colors[k];r+=c>>16&255;g+=c>>8&255;b+=c&255;a+=c>>>24;++n;
        }
        return n==0?0:quantize((a/n)<<24|(r/n)<<16|(g/n)<<8|b/n);
    }
    private final int[] scratchG = new int[4], scratchGK = new int[4];

    /** Ground of a reduced cell: upper median of the children's ground, color from that child. */
    private void reduceGround(int l, int i, int j, int n, int pn, int height) {
        int cnt = 0;
        for (int dj = 0; dj < 2; dj++) {
            for (int di = 0; di < 2; di++) {
                int k = (j * 2 + dj) * pn + (i * 2 + di);
                if (pyrH[l - 1][k] <= 0)
                    continue;
                scratchG[cnt] = pyrG[l - 1][k];
                scratchGK[cnt] = k;
                cnt++;
            }
        }
        int k = j * n + i;
        if (cnt == 0) {
            pyrG[l][k] = (short) height;
            pyrGC[l][k] = 0;
            return;
        }
        int sel = upperMedian(scratchG, cnt);
        int g = Math.min(height, scratchG[sel]);
        pyrG[l][k] = (short) g;
        pyrGC[l][k] = g < height ? pyrGC[l - 1][scratchGK[sel]] : 0;
    }

    private static short commonState(short[] states, int[] ks, int n, int preferred) {
        short best = states[preferred];
        int bestCount = 0;
        for (int a = 0; a < n; a++)
            if (states[ks[a]] == best)
                bestCount++;
        boolean water = LodColors.isWaterState(best & 0xFFFF);
        for (int a = 0; a < n; a++) {
            short v = states[ks[a]];
            if (v == best || LodColors.isWaterState(v & 0xFFFF) != water)
                continue;
            int c = 0;
            for (int b = 0; b < n; b++)
                if (states[ks[b]] == v)
                    c++;
            if (c > bestCount) {
                best = v;
                bestCount = c;
            }
        }
        return best;
    }

    /** Index (into hs) of the upper median of the first n entries: the 2nd highest of 3 or 4, else the highest. */
    private static int upperMedian(int[] hs, int n) {
        int first = 0;
        for (int i = 1; i < n; i++)
            if (hs[i] > hs[first])
                first = i;
        if (n < 3)
            return first;
        int second = -1;
        for (int i = 0; i < n; i++)
            if (i != first && (second < 0 || hs[i] > hs[second]))
                second = i;
        return second;
    }

    /** Quantizing colors lets neighboring cells merge into larger quads. */
    /** Rounds colors to multiples of 4 (so equal-looking cells merge), to the nearest: no darkening. */
    static int quantize(int argb) {
        int r = Math.min(252, ((argb >> 16 & 255) + 2) & ~3);
        int g = Math.min(252, ((argb >> 8 & 255) + 2) & ~3);
        int b = Math.min(252, ((argb & 255) + 2) & ~3);
        return (argb&0xFF000000) | r << 16 | g << 8 | b;
    }

    /**
     * Merges tiles read from disk into memory. Cells already known in memory win, except that an
     * authoritative (center) disk value replaces a non-authoritative memory value.
     */
    public void mergeLoaded(Region r, List<LodRegionIO.TileData> loaded, long now) {
        for (LodRegionIO.TileData d : loaded) {
            int span=tileSizeBlocks(d.level);
            if(clipWorld&&LodWorldBounds.area(d.tx*(long)span,d.tz*(long)span,span)==0)continue;
            LodTile t = tiles.get(tileKey(d.level, d.tx, d.tz));
            boolean fresh = t == null;
            if (fresh) {
                t = new LodTile(d.level, d.tx, d.tz);
                initializeWorldEdge(t);
                tiles.put(t.key, t);
                r.tiles.add(t);
                t.lastUsedMs = now;
            }
            boolean changed = false;
            if(t.level==0 && t.vegetation==null && d.vegetation!=null){t.vegetation=d.vegetation;changed=true;}
            for (int i = 0; i < CELL_COUNT; i++) {
                byte df = d.flags[i];
                if ((df & LodTile.KNOWN) == 0)
                    continue;
                if(t.worldEdge&&(LodWorldBounds.isOuterCell(t.level,t.tx,t.tz,i)
                        ||t.level>4&&LodWorldBounds.clippedRepresentative(t.level,t.tx,t.tz,i)&& (df&LodTile.CLIPPED_CENTER)==0))
                    continue;
                byte mf = t.flags[i];
                boolean take = (mf & LodTile.KNOWN) == 0 || ((df & LodTile.CENTER) != 0 && (mf & LodTile.CENTER) == 0);
                if (take) {
                    t.setCell(i, d.height[i], d.color[i], d.aux[i], d.topState[i], d.sideState[i], df);
                    t.setGround(i, d.ground[i], d.groundColor[i]);
                    t.setDetached(i,d.detached == null ? 0L : d.detached[i]);
                    t.setProvStride(i, (byte) 0);
                    changed = true;
                }
            }
            if (changed) {
                t.dataVersion++;
                t.meshInputVersion++;
                bumpNeighbors(t);
            }
            if (!fresh && changed)
                r.dirty = true;
        }
        r.state = REGION_LOADED;
    }

    /** Removes a region and all its tiles from memory. */
    public void removeRegion(Region r, Consumer<LodTile> onRemove) {
        for (LodTile t : r.tiles) {
            tiles.remove(t.key);
            onRemove.accept(t);
        }
        r.tiles.clear();
        regions.remove(r.key);
    }

    public void clear(Consumer<LodTile> onRemove) {
        for (LodTile t : tiles.valueCollection())
            onRemove.accept(t);
        tiles.clear();
        regions.clear();
    }
}

/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import java.util.Arrays;

import static makamys.neodymium.lod.LodMath.CELL_COUNT;

/** One LOD tile: a 16x16 grid of terrain cells at a single level. Owned by the client thread. */
public final class LodTile {
    LodFrustumCache frustumOwner;
    long frustumRevision,frustumBoundsRevision;
    boolean frustumVisible;
    TerrainHorizon horizonQueryOwner;
    long horizonQueryRevision,horizonQueryBoundsRevision;
    boolean horizonQueryHidden;
    boolean horizonQueryValid(TerrainHorizon horizon){return horizonQueryOwner==horizon&&horizonQueryRevision==horizon.revision()&&horizonQueryBoundsRevision==meshBoundsRevision;}
    boolean hiddenByHorizon(TerrainHorizon horizon){
        if(!horizonQueryValid(horizon)){
            int size=LodMath.tileSizeBlocks(level);
            double x=tx*(double)size,z=tz*(double)size,span=size,minY=meshMinY-2,maxY=meshMaxY+2;
            if(gpuBounds!=null){
                x=gpuAnchorX+(double)gpuBounds[0]-1;z=gpuAnchorZ+(double)gpuBounds[2]-1;
                span=Math.max(gpuBounds[3]-gpuBounds[0],gpuBounds[5]-gpuBounds[2])+2;
                minY=gpuBounds[1]-2;maxY=gpuBounds[4]+2;
            }
            horizonQueryHidden=horizon.hidden(x,z,span,minY,maxY);
            horizonQueryOwner=horizon;horizonQueryRevision=horizon.revision();horizonQueryBoundsRevision=meshBoundsRevision;
        }
        return horizonQueryHidden;
    }
    public static final byte KNOWN = 1;
    /** Exact data for this cell. At coarse levels it comes from one representative chunk. */
    public static final byte CENTER = 2;
    /** A tree trunk stands under the crown of this cell (fine levels only). */
    public static final byte TRUNK = 4;
    /**
     * Level 1: which blocks of the 2x2 cell the trunk covers, as a box: bit 3 x0, bit 4 x1, bit 5 z0, bit 6
     * z1 (block offsets 0 or 1). Exact for 1-block trunks and the 2x2 trunks of huge jungle trees.
     */
    public static final int TRUNK_BOX_SHIFT = 3;
    /** A retained cache entry sampled at the old midpoint, at levels 6 and above. */
    static final byte LEGACY_CENTER = (byte) 0x80;

    public final int level, tx, tz;
    public final long key;
    public final short[] height = new short[CELL_COUNT];
    /** Top color (water: already composited over the sea floor). */
    public final int[] color = new int[CELL_COUNT];
    /** Side color; for water cells the lit sea floor instead. */
    public final int[] aux = new int[CELL_COUNT];
    /** Block states ({@code id << 4 | meta}) shown on top and on the sides, for textures. */
    public final short[] topState = new short[CELL_COUNT];
    public final short[] sideState = new short[CELL_COUNT];
    /** Ground below tree crowns (top face height and color); for other cells ground = height, color 0. */
    public final short[] ground = new short[CELL_COUNT];
    public final int[] groundColor = new int[CELL_COUNT];
    public final long[] detached = new long[CELL_COUNT];
    public final byte[] flags = new byte[CELL_COUNT];
    /**
     * For provisional cells (KNOWN without CENTER): the grid stride of the sample they were copied from.
     * Finer samples replace coarser ones. 0 for exact cells. Not persisted (provisional cells loaded from
     * disk count as coarsest).
     */
    public final byte[] provStride = new byte[CELL_COUNT];
    /** Present only on exact, one-block tiles. Immutable and safe for mesher workers. */
    public LodVegetation vegetation;
    public int known;
    /** Number of cells with exact (non-provisional) data. */
    public int exact;
    /** Number of water cells. Tiles with water are drawn even under real chunks (for the sea floor). */
    public int waterCells;

    /** Incremented whenever the tile's own data changes. */
    public int dataVersion;
    /** Incremented whenever anything the mesh depends on changes (own data or neighbor edges). */
    public int meshInputVersion;
    boolean neighborInvalidationQueued;
    public int meshedVersion = -1;
    public boolean meshPending;
    public long lastMeshBuildMs;

    public long lastUsedMs;
    /** Fully hidden by real chunk meshes this selection; not meshed or drawn. */
    public boolean covered;
    /** Retain complete geometry already shown while a changed view prepares its replacement. */
    boolean wasDrawn;
    long retainedDetailStamp=Long.MIN_VALUE;
    boolean retainedDetailAllowed;
    boolean loadingDetailAllowed;
    long nativeCoverageStamp;
    boolean nativeCoverageValue;
    double workPriority;
    double selectionDistance;
    boolean focus;
    /** Published draw coverage in a row-major 4×4 grid across the tile. */
    int drawCoverageMask=LodDrawSelection.FULL_DRAW_MASK;

    boolean drawCoversChunk(int cx,int cz){
        if(drawCoverageMask==LodDrawSelection.FULL_DRAW_MASK)return true;
        int tileChunks=1<<level;
        int x=(cx-(tx<<level))*4/tileChunks,z=(cz-(tz<<level))*4/tileChunks;
        int chunkMask=level==0?LodDrawSelection.FULL_DRAW_MASK:level==1?0x33:1;
        return ((drawCoverageMask >>> (x+4*z))&chunkMask)==chunkMask;
    }

    // GPU state (managed by LodGpu)
    public int gpuFirstVertex = -1;
    public int gpuPage = -1;
    public int gpuVertexCount;
    int gpuResidentIndex = -1;
    long drawBuildMeshStamp;
    public int gpuAnchorX,gpuAnchorZ;
    public int gpuBytes;
    public int meshMinY, meshMaxY;
    public int[] gpuFaceCounts;
    int gpuWaterVertices;
    public float[] gpuBounds;
    public long gpuLayoutRevision;
    long meshBoundsRevision;

    void publishMeshBounds(int anchorX,int anchorZ,int minY,int maxY,float[] bounds){
        if(meshMinY!=minY||meshMaxY!=maxY||!Arrays.equals(gpuBounds,bounds)
                ||bounds!=null&&(gpuAnchorX!=anchorX||gpuAnchorZ!=anchorZ))++meshBoundsRevision;
        gpuAnchorX=anchorX;gpuAnchorZ=anchorZ;
        meshMinY=minY;meshMaxY=maxY;gpuBounds=bounds;
    }

    public LodTile(int level, int tx, int tz) {
        this.level = level;
        this.tx = tx;
        this.tz = tz;
        this.key = LodMath.tileKey(level, tx, tz);
    }

    public boolean isComplete() {
        return known == CELL_COUNT;
    }

    /** Every cell has exact (non-provisional) data. */
    public boolean isCompleteFor() {
        return exact == CELL_COUNT;
    }

    public boolean hasMesh() {
        return gpuFirstVertex >= 0;
    }

    /** The uploaded mesh was built from mostly good data (exact, or derived from the parent tile). */
    public boolean meshGood;
    public boolean meshComplete;

    /** Provisional stride of cells copied from an exact parent cell (as good as a stride-2 fill). */
    public static final byte STRIDE_FROM_PARENT = 2;

    /** Cells with exact data or from a sample at most 2 cells away (not a widely smeared single sample). */
    public int goodCells() {
        int n = 0;
        for (int i = 0; i < flags.length; i++)
            if ((flags[i] & CENTER) != 0 || (flags[i] & KNOWN) != 0 && provStride[i] > 0 && provStride[i] <= 2)
                n++;
        return n;
    }

    void setGround(int i, int g, int gc) {
        ground[i] = (short) g;
        groundColor[i] = gc;
    }

    void setCell(int i, int h, int c, int a, int ts, int ss, byte f) {
        boolean wasWater = (flags[i] & KNOWN) != 0 && LodColors.isWaterState(topState[i] & 0xFFFF);
        boolean isWater = LodColors.isWaterState(ts & 0xFFFF);
        waterCells += (isWater ? 1 : 0) - (wasWater ? 1 : 0);
        aux[i] = a;
        topState[i] = (short) ts;
        sideState[i] = (short) ss;
        if ((flags[i] & KNOWN) == 0)
            known++;
        if ((flags[i] & CENTER) == 0 && (f & CENTER) != 0)
            exact++;
        else if ((flags[i] & CENTER) != 0 && (f & CENTER) == 0)
            exact--;
        height[i] = (short) h;
        color[i] = c;
        flags[i] = f;
    }
}

/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

/**
 * The visible top surface of one chunk column: for each of the 16x16 block columns, the height of the
 * top face of the highest "surface" block, that block, the block whose sides show below it, the biome,
 * and for water the depth and the block at the bottom. Colors are resolved later on the client thread, so
 * samples can be produced on any thread.
 */
public final class LodSample {
    public static final int SOURCE_CLIENT = 0;
    public static final int SOURCE_DISK = 1;
    public static final int SOURCE_GENERATED = 2;
    public static final int SOURCE_SERVER = 3;

    public int chunkX, chunkZ;
    public final int source;
    private boolean pooled;
    private static final java.util.concurrent.ConcurrentLinkedQueue<LodSample> SPARES=new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final java.util.concurrent.atomic.AtomicInteger SPARE_COUNT=new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicLong reused=new java.util.concurrent.atomic.AtomicLong();

    /** Exclusive worker ownership until publication; returned only after client application. */
    public static LodSample borrowSparse(int x,int z) {
        LodSample sample=SPARES.poll();
        if(sample==null)sample=new LodSample(x,z,SOURCE_GENERATED);
        else {SPARE_COUNT.decrementAndGet();reused.incrementAndGet();}
        sample.chunkX=x;sample.chunkZ=z;sample.minLevel=0;sample.vegetation=null;sample.pooled=true;
        java.util.Arrays.fill(sample.trunk,(byte)0);java.util.Arrays.fill(sample.detached,0L);
        return sample;
    }

    public static void recycle(LodSample sample) {
        if(sample==null || !sample.pooled)return;
        sample.pooled=false;
        int count=SPARE_COUNT.incrementAndGet();
        if(count<=512)SPARES.add(sample);else SPARE_COUNT.decrementAndGet();
    }
    /** Minimum supported cell level for intentionally sparse, distant density samples. */
    public int minLevel;
    public LodVegetation vegetation;
    public final long[] detached = new long[256];
    /** Top face height (block y + 1) per column, index {@code z << 4 | x}. 0 = nothing there. */
    public final short[] height = new short[256];
    public final short[] block = new short[256];
    public final byte[] meta = new byte[256];
    /** The block whose sides are visible below the top (differs from {@link #block} under snow layers). */
    public final short[] sideBlock = new short[256];
    public final byte[] sideMeta = new byte[256];
    public final byte[] biome = new byte[256];
    /** For water columns: number of water blocks, and the block below them. */
    public final byte[] depth = new byte[256];
    public final short[] floorBlock = new short[256];
    public final byte[] floorMeta = new byte[256];
    /**
     * Where the top is a tree crown: the top face height of the ground below it, and the ground block.
     * Otherwise the same as the top.
     */
    public final short[] groundHeight = new short[256];
    public final short[] groundBlock = new short[256];
    public final byte[] groundMeta = new byte[256];
    /** 1 where a tree trunk (log) stands under the crown. */
    public final byte[] trunk = new byte[256];

    /** Exact raw-column equality after decoration; only useful for coarse samples. */
    boolean uniformSurface(){
        if(trunk[0]!=0||detached[0]!=0)return false;
        for(int i=1;i<256;++i)if(height[i]!=height[0]||block[i]!=block[0]||meta[i]!=meta[0]
                ||sideBlock[i]!=sideBlock[0]||sideMeta[i]!=sideMeta[0]||biome[i]!=biome[0]
                ||depth[i]!=depth[0]||floorBlock[i]!=floorBlock[0]||floorMeta[i]!=floorMeta[0]
                ||groundHeight[i]!=groundHeight[0]||groundBlock[i]!=groundBlock[0]||groundMeta[i]!=groundMeta[0]
                ||trunk[i]!=0||detached[i]!=0)return false;
        return true;
    }

    /** Post-decoration proof. A sparse 2x2 source can still contain a
     * nonuniform tree, snow cover, trunk or detached surface; reject those. */
    boolean uniformQuadrants(){
        if(minLevel!=3||source!=SOURCE_GENERATED)return false;
        for(int i=0;i<256;i++){
            int j=i&136; // first column of this aligned 8x8
            if(trunk[i]!=0||detached[i]!=0||height[i]!=height[j]||block[i]!=block[j]||meta[i]!=meta[j]
                    ||sideBlock[i]!=sideBlock[j]||sideMeta[i]!=sideMeta[j]||biome[i]!=biome[j]
                    ||depth[i]!=depth[j]||floorBlock[i]!=floorBlock[j]||floorMeta[i]!=floorMeta[j]
                    ||groundHeight[i]!=groundHeight[j]||groundBlock[i]!=groundBlock[j]||groundMeta[i]!=groundMeta[j])
                return false;
        }
        return true;
    }

    public LodSample(int chunkX, int chunkZ, int source) {
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.source = source;
    }
}

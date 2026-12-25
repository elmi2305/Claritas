/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import net.minecraft.src.Block;
import net.minecraft.src.BlockLog;
import net.minecraft.src.Chunk;
import net.minecraft.src.EnumSkyBlock;
import net.minecraft.src.Material;
import net.minecraft.src.NBTTagCompound;
import net.minecraft.src.NBTTagList;

/** Extracts {@link LodSample}s from loaded chunks, saved chunk NBT, or raw generator output. */
public final class LodSampler {
    private static final int DETACHED_AIR_GAP = 24;
    private static final int MIN_EXPOSED_SKYLIGHT = 8;
    private LodSampler() {}

    /** Block access for one column: id and metadata at a height. */
    interface Column {
        int id(int y);

        int meta(int y);

        default int skyLight(int y) { return 0; }
    }

    /** Whether a block counts as the visible surface of a column (as seen from far away). */
    static boolean isSurface(int id) {
        if (id <= 0 || id >= Block.blocksList.length)
            return false;
        Block b = Block.blocksList[id];
        if (b == null)
            return false;
        // Grass tufts, flowers, saplings, vines: too small to show from far away (and not solid ground).
        if (b.blockMaterial == Material.plants || b.blockMaterial == Material.vine)
            return false;
        if (Block.lightOpacity[id] > 0 || b.blockMaterial == Material.cactus)
            return true;
        if (Block.snow != null && id == Block.snow.blockID)
            return true;
        return b.blockMaterial != null && b.blockMaterial.isLiquid();
    }

    /** Leaves and logs: tree parts, which LOD terrain renders as crowns above the ground. */
    static boolean isTree(int id) {
        if (id <= 0 || id >= Block.blocksList.length)
            return false;
        Block b = Block.blocksList[id];
        return b != null && (b.blockMaterial == Material.leaves || b instanceof BlockLog);
    }

    static boolean isLeaves(int id) {
        if (id <= 0 || id >= Block.blocksList.length)
            return false;
        Block b = Block.blocksList[id];
        return b != null && b.blockMaterial == Material.leaves;
    }

    static boolean isLog(int id) {
        return id > 0 && id < Block.blocksList.length && Block.blocksList[id] instanceof BlockLog;
    }

    static boolean isWater(int id) {
        if (id <= 0 || id >= Block.blocksList.length)
            return false;
        Block b = Block.blocksList[id];
        return b != null && b.blockMaterial == Material.water;
    }

    /** Scans one column from {@code top} down and fills index {@code i} of the sample. */
    static void scan(LodSample s, int i, Column col, int top) {
        for (int y = top; y >= 0; y--) {
            int id = col.id(y);
            if (!isSurface(id))
                continue;
            int meta = visibleMeta(id,col.meta(y));
            if (Block.snow != null && id == Block.snow.blockID && y > 1) {
                // BTW lets snow settle on top of grass tufts and flowers: from afar that is snowy ground.
                int below = col.id(y - 1);
                if (below > 0 && !isSurface(below) && !isTree(below))
                    y--;
            }
            s.height[i] = (short) (y + 1);
            s.block[i] = (short) id;
            s.meta[i] = (byte) meta;
            s.sideBlock[i] = (short) id;
            s.sideMeta[i] = s.meta[i];
            s.groundHeight[i] = s.height[i];
            s.groundBlock[i] = s.block[i];
            s.groundMeta[i] = s.meta[i];
            int crown = isTree(id) ? y : (Block.snow != null && id == Block.snow.blockID && y > 0 && isTree(col.id(y - 1)) ? y - 1 : -1);
            if (crown >= 0) {
                // Below the top crown (its leaves, down to the first gap) comes the "ground" the LOD shows
                // under it: the next surface, which in dense forests is often a lower crown or a bush,
                // else the soil. Trunks and branches (logs) don't count.
                int gy = crown;
                while (gy >= 0 && isLeaves(col.id(gy)))
                    gy--;
                for (; gy >= 0; gy--) {
                    int gid = col.id(gy);
                    if (gid <= 0 || isLog(gid) || !isSurface(gid))
                        continue;
                    s.groundHeight[i] = (short) (gy + 1);
                    s.groundBlock[i] = (short) gid;
                    s.groundMeta[i] = (byte) col.meta(gy);
                    break;
                }
                // A trunk is a log standing on the soil; logs only higher up are branches.
                for (int sy = gy; sy >= 0; sy--) {
                    int sid = col.id(sy);
                    if (sid <= 0 || isTree(sid) || !isSurface(sid))
                        continue;
                    if (isLog(col.id(sy + 1)))
                        s.trunk[i] = 1;
                    if (gy - sy > 3) {
                        // The lower surface is a crown high above the soil. The LOD draws the ground layer
                        // as solid columns, so that would be a pillar of leaves: show the soil instead.
                        s.groundHeight[i] = (short) (sy + 1);
                        s.groundBlock[i] = (short) sid;
                        s.groundMeta[i] = (byte) col.meta(sy);
                    }
                    break;
                }
            }
            if (Block.snow != null && id == Block.snow.blockID && y > 0) {
                // Snow layer: the block underneath shows on the sides.
                int under = col.id(y - 1);
                if (under > 0) {
                    s.sideBlock[i] = (short) under;
                    s.sideMeta[i] = (byte) visibleMeta(under,col.meta(y - 1));
                }
            } else if (isWater(id) || Block.blocksList[id].blockMaterial == Material.ice) {
                int d = 1;
                int fy = y - 1;
                while (fy >= 0 && isWater(col.id(fy))) {
                    fy--;
                    d++;
                }
                s.depth[i] = (byte) Math.min(127, d);
                if (fy >= 0) {
                    s.floorBlock[i] = (short) col.id(fy);
                    s.floorMeta[i] = (byte) col.meta(fy);
                }
            }
            return;
        }
    }

    /** Samples a loaded chunk. Must be called on the thread that owns the chunk. */
    static int visibleMeta(int id,int meta) {
        return Block.blocksList[id] instanceof net.minecraft.src.BlockLeaves ? meta&3 : meta;
    }

    private static int state(Column col, int y, int id) {
        return id << 4 | visibleMeta(id, col.meta(y));
    }

    private static boolean isBuiltRoof(int id) {
        Block block = Block.blocksList[id];
        return block == Block.planks || block == Block.brick || block == Block.stoneBrick
                || block == Block.cobblestone;
    }

    /** A tall gap can separate terrain layers everywhere. In saved or live terrain, skylight
     * under an overhang or a constructed underside can also identify a short exposed gap. */
    private static void scanFull(LodSample sample, int i, Column col, int top, LodVegetation.Builder detail) {
        int roof = -1, base = -1, roofId = 0, baseId = 0;
        int groundTop = top, detachedBase = -1, solidDepth = 0;
        boolean authoritative = sample.source != LodSample.SOURCE_GENERATED;
        for (int y = top; y >= 0; --y) {
            int id = col.id(y);
            if (isSurface(id)) {
                if (roof < 0 && !isTree(id) || detachedBase >= 0) {
                    // The exposed water/ice surface must survive a sealed cave
                    // beneath its floor. That buried ceiling is not an exposed
                    // bridge; detaching it would sample away the entire ocean.
                    Material material=Block.blocksList[id].blockMaterial;
                    if(material.isLiquid()||material==Material.ice)break;
                    if(roof<0){
                        roof = y;
                        roofId = id;
                    }
                    // The first gap may be a room inside a sky build. Search
                    // through thin floors for open sky underneath, but never
                    // look through a lake or a thick ground mass for caves.
                    if(detachedBase>=0 && (isTree(id)||++solidDepth>=DETACHED_AIR_GAP))break;
                }
                base = y;
                baseId = id;
            } else if (roof >= 0 && base!=detachedBase && (base - y >= DETACHED_AIR_GAP
                    || detachedBase<0 && authoritative && id == 0 && y == base - 1
                        && (isBuiltRoof(baseId) || col.skyLight(y) >= MIN_EXPOSED_SKYLIGHT))) {
                detachedBase=base;
                solidDepth=0;
                groundTop = y;
            }
        }
        if(detachedBase>=0){
            int bottomState=state(col,detachedBase,col.id(detachedBase));
            int topState=state(col,roof,roofId);
            long surface=DetachedSurface.pack(detachedBase,roof+1,topState,bottomState,sample.biome[i]&255);
            if(bottomState!=topState){
                int end=detachedBase+1;
                while(end<roof&&state(col,end,col.id(end))==bottomState)++end;
                surface=DetachedSurface.withFoundation(surface,end-detachedBase);
            }
            sample.detached[i]=surface;
        }
        scan(sample, i, col, groundTop);
        detail.scan(i, col, top, sample.biome[i] & 255, sample.detached[i]);
    }

    public static LodSample sample(Chunk chunk, int source) {
        return sample(chunk,source,-1);
    }

    static LodSample sample(Chunk chunk, int source, int flatBaseHeight) {
        LodSample s = new LodSample(chunk.xPosition, chunk.zPosition, source);
        int top = chunk.getTopFilledSegment() + 15;
        byte[] biomes = chunk.getBiomeArray();
        LodVegetation.Builder vegetation=new LodVegetation.Builder(flatBaseHeight);
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = z << 4 | x;
                final int fx = x, fz = z;
                Column column=new Column() {
                    public int id(int y) { return chunk.getBlockID(fx, y, fz); }
                    public int meta(int y) { return chunk.getBlockMetadata(fx, y, fz); }
                    public int skyLight(int y) { return chunk.getSavedLightValue(EnumSkyBlock.Sky, fx, y, fz); }
                };
                s.biome[i] = biomes != null && biomes.length == 256 ? biomes[i] : 0;
                scanFull(s, i, column, top, vegetation);
            }
        }
        vegetation.finish(s);return s;
    }

    /** Sample the preset layers without constructing or populating a world chunk. */
    public static LodSample sampleFlat(int cx,int cz,net.minecraft.src.FlatGeneratorInfo preset){
        short[] blocks=new short[256];byte[] metas=new byte[256];int top=0;
        for(Object entry:preset.getFlatLayers()){
            net.minecraft.src.FlatLayerInfo layer=(net.minecraft.src.FlatLayerInfo)entry;
            int end=Math.min(256,layer.getMinY()+layer.getLayerCount());
            for(int y=Math.max(0,layer.getMinY());y<end;++y){blocks[y]=(short)layer.getFillBlock();metas[y]=(byte)layer.getFillBlockMeta();}
            top=Math.max(top,end);
        }
        LodSample sample=new LodSample(cx,cz,LodSample.SOURCE_GENERATED);
        Column column=new Column(){public int id(int y){return blocks[y]&65535;}public int meta(int y){return metas[y]&15;}};
        for(int i=0;i<256;++i){scan(sample,i,column,top-1);sample.biome[i]=(byte)preset.getBiome();}
        return sample;
    }

    /** Samples raw terrain output in {@code x << 11 | z << 7 | y} layout, 128 high. */
    public static LodSample sampleRaw(int cx, int cz, short[] blocks, byte[] metas, byte[] biomeIds, int source) {
        LodSample s = new LodSample(cx, cz, source);
        int height = blocks.length / 256;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = z << 4 | x;
                final int base = x << 11 | z << 7;
                scan(s, i, new Column() {
                    public int id(int y) { return blocks[base | y]; }
                    public int meta(int y) { return metas != null ? metas[base | y] : 0; }
                }, height - 1);
                s.biome[i] = biomeIds[i];
            }
        }
        return s;
    }

    /** Samples a chunk from its saved Anvil NBT ("Level" compound), without constructing a Chunk. */
    static LodSample sampleNBT(NBTTagCompound level, int cx, int cz, int source, int flatBaseHeight) {
        LodVegetation.Builder vegetation=new LodVegetation.Builder(flatBaseHeight);
        NBTTagList sections = level.getTagList("Sections");
        byte[][] blocks = new byte[16][];
        byte[][] add = new byte[16][];
        byte[][] data = new byte[16][];
        byte[][] sky = new byte[16][];
        int maxSection = -1;
        for (int k = 0; k < sections.tagCount(); k++) {
            NBTTagCompound sec = (NBTTagCompound) sections.tagAt(k);
            int y = sec.getByte("Y") & 255;
            if (y >= 16)
                continue;
            blocks[y] = sec.getByteArray("Blocks");
            if (sec.hasKey("Add"))
                add[y] = sec.getByteArray("Add");
            data[y] = sec.getByteArray("Data");
            sky[y] = sec.getByteArray("SkyLight");
            if (blocks[y] != null && blocks[y].length == 4096)
                maxSection = Math.max(maxSection, y);
        }
        byte[] biomes = level.hasKey("Biomes") ? level.getByteArray("Biomes") : null;

        LodSample s = new LodSample(cx, cz, source);
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = z << 4 | x;
                final int col = z << 4 | x;
                Column column=new Column() {
                    public int id(int y) {
                        byte[] b = blocks[y >> 4];
                        if (b == null || b.length != 4096)
                            return 0;
                        int idx = (y & 15) << 8 | col;
                        int id = b[idx] & 255;
                        if (add[y >> 4] != null)
                            id |= nibble(add[y >> 4], idx) << 8;
                        return id;
                    }

                    public int meta(int y) {
                        byte[] d = data[y >> 4];
                        return d != null ? nibble(d, (y & 15) << 8 | col) : 0;
                    }

                    public int skyLight(int y) {
                        byte[] light = sky[y >> 4];
                        return light != null && light.length == 2048 ? nibble(light, (y & 15) << 8 | col) : 0;
                    }
                };
                s.biome[i] = biomes != null && biomes.length == 256 ? biomes[i] : 0;
                scanFull(s, i, column, maxSection * 16 + 15, vegetation);
            }
        }
        vegetation.finish(s);return s;
    }

    private static int nibble(byte[] arr, int idx) {
        int v = arr[idx >> 1];
        return (idx & 1) == 0 ? v & 15 : (v >> 4) & 15;
    }
}

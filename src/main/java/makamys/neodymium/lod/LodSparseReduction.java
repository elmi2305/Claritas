package makamys.neodymium.lod;

import net.minecraft.src.Block;
import net.minecraft.src.BlockGrass;

/** Reduce a finished, exclusively owned generated input on its existing worker.
 * No loading, GL, world, region or live store access. Color lookup reads the
 * already-built palette; an atlas rebuild before publication invalidates it.
 * Keep the original input intact until the normal client guards have run. */
final class LodSparseReduction {
    private LodSparseReduction(){}

    private static final class Work {
        // Only the pyramid is used. Never allocate a tile or load a region.
        final LodStore scratch=new LodStore(r->{throw new AssertionError("worker region");},false);
        final int[] colors=new int[256],aux=new int[256],groundColor=new int[256];
        final short[] top=new short[256],side=new short[256],ground=new short[256];
    }
    private static final ThreadLocal<Work> WORK=ThreadLocal.withInitial(Work::new);

    /** A sparse result cannot supply dense cells. Full columns retain
     * all 341 cells including exact trunk masks at L0 and L1. */
    static final class Result {
        final LodSample source;
        final int version,level;
        final boolean quadrants;
        final short[] states;
        final int[] colors;
        final long[] detached;
        final byte[] trunks;

        Result(LodSample sample,int version,boolean quadrants){
            source=sample;level=sample.minLevel;this.version=version;this.quadrants=quadrants;
            int count=level==4?1:level==3?5:341;
            trunks=level==0?new byte[count]:null;
            states=new short[count*4];colors=new int[count*3];detached=new long[count];
        }
        boolean valid(LodSample sample,int minimum){
            return sample==source&&sample.minLevel==level&&minimum>=level&&version==LodColors.version;
        }
    }

    static Result reduce(LodSample s){
        if(s.source!=LodSample.SOURCE_GENERATED)return null;
        if(s.minLevel!=0&&(s.minLevel<3||s.minLevel>4||s.vegetation!=null))return null;
        int version=LodColors.version;
        Work w=WORK.get();
        boolean uniform=s.minLevel==4&&s.uniformSurface();
        boolean quadrants=s.uniformQuadrants();
        resolve(s,w.colors,w.aux,w.top,w.side,w.ground,w.groundColor,uniform,quadrants);
        w.scratch.reduceInput(s,w.colors,w.aux,w.top,w.side,w.ground,w.groundColor,s.minLevel,uniform,quadrants);
        if(version!=LodColors.version)return null;
        Result result=new Result(s,version,quadrants);
        w.scratch.copyReduction(result);
        return result;
    }

    // The same color and material conversion is used on both paths.
    static void resolve(LodSample s,int[] colors,int[] aux,short[] top,short[] side,
                        short[] groundHeight,int[] groundColor,boolean uniform,boolean quadrants){
        for(int column=0,limit=uniform?1:quadrants?4:256;column<limit;column++){
            int i=quadrants?(column&1)*8+(column>>1)*128:column;
            if (s.height[i] <= 0) {
                colors[i]=aux[i]=groundColor[i]=0;top[i]=side[i]=groundHeight[i]=0;continue;
            }
            int biome = s.biome[i] & 255;
            int id = s.block[i], meta = s.meta[i] & 15;
            top[i] = (short) (id << 4 | meta);
            side[i] = (short) (s.sideBlock[i] << 4 | (s.sideMeta[i] & 15));
            groundHeight[i] = s.groundHeight[i];
            groundColor[i] = s.groundHeight[i] < s.height[i]
                    ? LodColors.topColor(s.groundBlock[i], s.groundMeta[i] & 15, biome) : 0;
            if (s.depth[i] > 0) {
                groundHeight[i]=(short)Math.max(0,s.height[i]-(s.depth[i]&255));
                side[i]=(short)((s.floorBlock[i]&65535)<<4 | (s.floorMeta[i]&15));
                // Store surface and floor separately. The shader uses the actual dynamic
                // lightmap (including gamma/night vision) and the texture's per-texel alpha.
                colors[i] = LodColors.topColor(id,meta,biome);
                int floor = LodColors.topColor(s.floorBlock[i], s.floorMeta[i] & 15, biome);
                int light = Math.max(0,15-3*(s.depth[i]&255));
                aux[i] = (floor&0xFFFFFF) | (light*17)<<24;
            } else {
                colors[i] = LodColors.topColor(id, meta, biome);
                if (LodSampler.isTree(id) || LodSampler.isTree(s.sideBlock[i])) {
                    // Real tree crowns look a little less saturated from afar (trunks, shadows, holes).
                    colors[i] = LodColors.desaturate(colors[i], 0.12f);
                }
                boolean snowyGrass = Block.snow != null && id == Block.snow.blockID && Block.blocksList[s.sideBlock[i]] instanceof BlockGrass;
                aux[i] = snowyGrass ? LodColors.snowySideColor() : LodColors.sideColor(s.sideBlock[i], s.sideMeta[i] & 15, biome);
                if (LodSampler.isTree(s.sideBlock[i]))
                    aux[i] = LodColors.desaturate(aux[i], 0.12f);
            }
        }
    }
}

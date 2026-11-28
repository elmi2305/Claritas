package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.util.*;
import net.minecraft.src.*;
import makamys.neodymium.mixin.lod.ChunkGeneratorMixin;

/** Execute the actual old mixin sampler against the new prepare/reduce path, without a GL context. */
public final class LodSparseTerrainCheck {
    static final class CountingManager extends WorldChunkManager {
        int calls;
        CountingManager(long seed){super(seed,WorldType.DEFAULT);}
        @Override public BiomeGenBase[] getBiomesForGeneration(BiomeGenBase[] out,int x,int z,int w,int h){
            ++calls;return super.getBiomesForGeneration(out,x,z,w,h);
        }
    }
    static Object get(Object target,Class<?> type,String name)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);return f.get(target);}
    static void set(Object target,Class<?> type,String name,Object value)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);f.set(target,value);}
    static final class Sampler extends ChunkGeneratorMixin {
        final ChunkProviderGenerate generator;final Method initialize;final CountingManager manager;
        Sampler(long seed)throws Exception{
            generator=new ChunkProviderGenerate(null,seed,false);manager=new CountingManager(seed);setLodBiomeManager(manager);
            for(String name:new String[]{"noiseGen1","noiseGen2","noiseGen3","noiseGen6"})set(this,ChunkGeneratorMixin.class,name,get(generator,ChunkProviderGenerate.class,name));
            initialize=ChunkProviderGenerate.class.getDeclaredMethod("initializeNoiseField",double[].class,int.class,int.class,int.class,int.class,int.class,int.class);initialize.setAccessible(true);
        }
        protected double[] initializeNoiseField(double[] data,int x,int y,int z,int w,int h,int d){
            try{set(generator,ChunkProviderGenerate.class,"biomesForGeneration",get(this,ChunkGeneratorMixin.class,"biomesForGeneration"));return (double[])initialize.invoke(generator,data,x,y,z,w,h,d);}
            catch(Exception error){throw new RuntimeException(error);}
        }
    }
    static void equal(LodSample a,LodSample b,String where){
        if(!Arrays.equals(a.height,b.height)||!Arrays.equals(a.block,b.block)||!Arrays.equals(a.meta,b.meta)||!Arrays.equals(a.biome,b.biome)
                ||!Arrays.equals(a.depth,b.depth)||!Arrays.equals(a.floorBlock,b.floorBlock)||!Arrays.equals(a.floorMeta,b.floorMeta)
                ||!Arrays.equals(a.groundHeight,b.groundHeight)||!Arrays.equals(a.groundBlock,b.groundBlock)||!Arrays.equals(a.sideBlock,b.sideBlock))throw new AssertionError(where);
    }
    public static void main(String[] args)throws Exception{
        LodMeshHeightSnapshotCheck.initializeBlocks();int count=0;
        Random random=new Random(0x54df731);
        for(long seed:new long[]{0,12345,-48235819,Long.MIN_VALUE,Long.MAX_VALUE}){
            Sampler sampler=new Sampler(seed);
            for(int level=2;level<=4;++level)for(int n=0;n<40;++n){
                int cx=n<4?new int[]{0,-1,1874999,-1875000}[n]:random.nextInt(32769)-16384;
                int cz=n<4?new int[]{0,1,-1875000,1874999}[n]:random.nextInt(32769)-16384;
                LodSample expected=sampler.sampleLodSparseSurface(cx,cz,level);
                sampler.manager.calls=0;LodSparseTerrain terrain=sampler.prepareLodSparseTerrain(cx,cz,level,seed);
                if(sampler.manager.calls!=1)throw new AssertionError("Repeated biome graph queries at L"+level+": "+sampler.manager.calls);
                if(n==0){
                    // The original request can still be queued while another request reuses worker scratch.
                    LodSparseTerrain intervening=sampler.prepareLodSparseTerrain(379,-174,level==4?2:level+1,seed);
                    LodSample.recycle(intervening.finish(intervening.referenceNoise()));
                }
                double[] noise=terrain.referenceNoise(), batch=new double[noise.length+104];
                Arrays.fill(batch,Double.NaN);
                System.arraycopy(noise,0,batch,52,noise.length);
                LodSample actual=terrain.finish(batch,52);equal(expected,actual,seed+" "+cx+","+cz+" L"+level);
                LodSample.recycle(expected);LodSample.recycle(actual);++count;
            }
        }
        System.out.println("PASS sparse prepare/reduce parity: "+count+" cases, 5 seeds, levels 2..4, negative and world-edge coordinates");
    }
}

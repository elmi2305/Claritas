package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;

/** Compare the coarse fast path with the complete reduction on identical raw columns. */
public class LodUniformCoarseSampleCheck {
    static void compare(LodStore a,LodStore b)throws Exception{
        if(a.tiles.size()!=b.tiles.size())throw new AssertionError("Tile count");
        for(LodTile t:a.tiles.valueCollection()){
            LodTile other=b.tiles.get(t.key);if(other==null)throw new AssertionError("Missing tile");
            for(String name:new String[]{"height","color","aux","topState","sideState","ground","groundColor","detached","flags","provStride","known","exact","dataVersion","meshInputVersion"}){
                Field f=LodTile.class.getField(name);if(!Objects.deepEquals(f.get(t),f.get(other)))throw new AssertionError(name+" at "+t.key);
            }
        }
    }
    public static void main(String[] args)throws Exception{
        LodSample probe=new LodSample(0,0,LodSample.SOURCE_GENERATED);
        if(!probe.uniformSurface())throw new AssertionError("Uniform fixture");
        int fields=0;
        for(Field f:LodSample.class.getFields())if(f.getType().isArray()){
            Object array=f.get(probe);Class<?> c=f.getType().componentType();
            if(c==short.class)Array.setShort(array,17,(short)1);else if(c==byte.class)Array.setByte(array,17,(byte)1);else if(c==long.class)Array.setLong(array,17,1L);else throw new AssertionError(c);
            if(probe.uniformSurface())throw new AssertionError("Ignored changed raw field "+f.getName());
            if(c==short.class)Array.setShort(array,17,(short)0);else if(c==byte.class)Array.setByte(array,17,(byte)0);else Array.setLong(array,17,0L);++fields;
        }
        LodStore reference=new LodStore(r->r.state=LodStore.REGION_LOADED,false),fast=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        reference.maxLevel=fast.maxLevel=8;Random random=new Random(0x756e69666f726dL);
        for(int iteration=0;iteration<2000;++iteration){
            LodSample s=new LodSample(random.nextInt(128)-64,random.nextInt(128)-64,LodSample.SOURCE_GENERATED);s.minLevel=4;
            short h=(short)(iteration%13==0?0:20+random.nextInt(200)),g=(short)Math.max(0,h-random.nextInt(8));
            Arrays.fill(s.height,h);Arrays.fill(s.groundHeight,g);Arrays.fill(s.block,(short)2);Arrays.fill(s.sideBlock,(short)3);
            int[] colors=new int[256],aux=new int[256],gc=new int[256];short[] top=new short[256],side=new short[256],ground=new short[256];
            Arrays.fill(colors,random.nextInt());Arrays.fill(aux,random.nextInt());Arrays.fill(gc,iteration%3==0?0:random.nextInt());
            Arrays.fill(top,(short)(16+iteration%64));Arrays.fill(side,(short)(48+iteration%64));Arrays.fill(ground,g);
            int min=4+iteration%5;
            reference.applySample(s,colors,aux,top,side,ground,gc,min,iteration+1);
            if ((iteration & 1) == 0) {
                // The renderer shares scratch arrays with earlier samples.
                Arrays.fill(colors, 1, 256, 0x123456);
                Arrays.fill(aux, 1, 256, 0x654321);
                Arrays.fill(gc, 1, 256, 0x723411);
                Arrays.fill(top, 1, 256, (short) 119);
                Arrays.fill(side, 1, 256, (short) 120);
                Arrays.fill(ground, 1, 256, (short) 241);
            }
            fast.applySample(s,colors,aux,top,side,ground,gc,min,iteration+1,s.uniformSurface());
            if(iteration%100==0)compare(reference,fast);
        }
        compare(reference,fast);
        System.out.println("PASS: all "+fields+" raw array fields reject nonuniform columns; 2000 coarse applications match complete reduction across levels, unknown surfaces and negative coordinates");
    }
}

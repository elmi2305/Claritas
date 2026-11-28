package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;

/** Actual private coverage cache: pass isolation, no premature publication and no duplicate classification. */
public class LodNativeCoverageStampCheck {
    static Object unsafe;static Method allocate;
    static <T>T blank(Class<T> c)throws Exception{return c.cast(allocate.invoke(unsafe,c));}
    static Field field(Class<?> c,String name)throws Exception{Field f=c.getDeclaredField(name);f.setAccessible(true);return f;}
    static void set(Object o,String name,Object value)throws Exception{field(o.getClass(),name).set(o,value);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        LodManager manager=blank(LodManager.class);LodGpu gpu=blank(LodGpu.class);byte[] mask=new byte[LodGpu.MASK_SIZE*LodGpu.MASK_SIZE];set(gpu,"mask",mask);
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);set(manager,"store",store);set(manager,"gpu",gpu);set(manager,"activeRegions",new LodLongSet());
        set(manager,"view",new LodView());set(manager,"camY",68d);set(manager,"realFar",10000f);set(manager,"nativeCoverageStampSequence",1L);
        Class<?> type=Class.forName("makamys.neodymium.lod.LodManager$SelectionBuild");Object build=blank(type);set(build,"this$0",manager);set(build,"coverageStamp",1L);
        List<LodTile> classified=new ArrayList<>();BitSet flags=new BitSet();set(build,"classified",classified);set(build,"classifiedCovered",flags);set(build,"drawKeys",new LodLongSet());
        Method covered=type.getDeclaredMethod("covered",LodTile.class),reset=type.getDeclaredMethod("resetNativeCoverage");covered.setAccessible(true);reset.setAccessible(true);
        LodTile first=store.getOrCreate(0,0,0,1);mask[0]=(byte)255;set(build,"allowNativeCoverage",true);
        for(int i=0;i<10000;++i)if(!(boolean)covered.invoke(build,first))throw new AssertionError("Cached native coverage changed");
        if(classified.size()!=1||!flags.get(0)||first.covered)throw new AssertionError("Duplicate classification or premature public coverage");
        reset.invoke(build);if((boolean)covered.invoke(build,first)||classified.size()!=1||flags.get(0))throw new AssertionError("Reset reused old true stamp");
        Random random=new Random(0x7374616d70L);
        for(int i=0;i<500;++i){
            reset.invoke(build);boolean allow=random.nextBoolean();set(build,"allowNativeCoverage",allow);Arrays.fill(mask,(byte)255);
            int level=random.nextInt(5),tx=random.nextInt(9)-4,tz=random.nextInt(9)-4,n=1<<level;
            LodTile tile=store.getOrCreate(level,tx,tz,i+2);tile.waterCells=random.nextInt(3)==0?1:0;boolean all=random.nextBoolean();
            if(!all)mask[(((tz*n)&255)<<8)|((tx*n)&255)]=0;
            boolean expected=allow&&level<=3&&tile.waterCells==0&&all,actual=(boolean)covered.invoke(build,tile);
            if(actual!=expected||tile.covered||classified.size()!=1||flags.get(0)!=expected)throw new AssertionError("Coverage oracle differs at case "+i);
        }
        System.out.println("PASS: 10000 repeated queries classify once; resets discard prior true/false stamps; 500 ownership/level/water cases match independent coverage oracle without publishing private flags");
    }
}

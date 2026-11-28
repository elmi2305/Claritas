package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.src.*;

/** Real refill with a busy near tile: far coarse requests must receive a bounded reserved share. */
public class LodCoarseRequestFairnessCheck {
    static Object unsafe;static Method allocate;
    static <T> T blank(Class<T> c)throws Exception{return c.cast(allocate.invoke(unsafe,c));}
    static void set(Object o,Class<?> c,String name,Object value)throws Exception{Field f=c.getDeclaredField(name);f.setAccessible(true);f.set(o,value);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        LodManager manager=blank(LodManager.class);WorldClient world=blank(WorldClient.class);
        makamys.neodymium.config.Config.lodDistance=16384;
        IChunkProvider provider=(IChunkProvider)Proxy.newProxyInstance(IChunkProvider.class.getClassLoader(),new Class<?>[]{IChunkProvider.class},(proxy,method,values)->{
            if(method.getName().equals("provideChunk"))return null;
            throw new AssertionError("Unexpected world query "+method);
        });
        set(world,World.class,"chunkProvider",provider);set(manager,LodManager.class,"world",world);
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        LodTile fine=store.getOrCreate(5,0,0,1),coarse=store.getOrCreate(13,1,0,1);fine.selectionDistance=128;coarse.selectionDistance=131072;
        // Match the observed starvation: the 8x8 progressive pass is complete,
        // but the remaining centers lose every refill to nearer fine work.
        for(int z=0;z<16;z+=2)for(int x=0;x<16;x+=2)coarse.flags[z*16+x]=(byte)(LodTile.KNOWN|LodTile.CENTER);
        coarse.known=coarse.exact=64;
        set(manager,LodManager.class,"store",store);set(manager,LodManager.class,"leaves",List.of(fine,coarse));
        set(manager,LodManager.class,"workLeaves",List.of(fine,coarse));set(manager,LodManager.class,"focusLeaves",List.of());
        set(manager,LodManager.class,"mainQueue",new ConcurrentLinkedQueue<Runnable>());set(manager,LodManager.class,"ioOutstanding",new AtomicInteger());
        LodLongMap<Long> requests=new LodLongMap<>();set(manager,LodManager.class,"requested",requests);
        set(manager,LodManager.class,"clientSampleCache",new LodClientSampleCache(4096));
        Method refill=LodManager.class.getDeclaredMethod("requestData",long.class);refill.setAccessible(true);refill.invoke(manager,100_000L);
        int far=0;for(int z=0;z<16;++z)for(int x=0;x<16;++x)
            if(requests.containsKey(LodMath.chunkKey(LodMath.coarseSampleChunk(coarse.level,coarse.tx,x),
                    LodMath.coarseSampleChunk(coarse.level,coarse.tz,z))))++far;
        if(far!=16||requests.size()!=256)throw new AssertionError("Near work starved coarse reserve or exceeded budget: far="+far+" total="+requests.size());
        System.out.println("PASS: busy near tile receives 240 requests, far coarse tile 16, with total refill capped at 256");
    }
}

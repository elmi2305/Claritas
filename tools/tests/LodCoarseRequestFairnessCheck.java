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
        set(manager,LodManager.class,"mainQueue",new LodFirstArrivals());set(manager,LodManager.class,"ioOutstanding",new AtomicInteger());
        LodLongMap<Long> requests=new LodLongMap<>();set(manager,LodManager.class,"requested",requests);
        set(manager,LodManager.class,"clientSampleCache",new LodClientSampleCache(4096));
        Method refill=LodManager.class.getDeclaredMethod("requestData",long.class);refill.setAccessible(true);refill.invoke(manager,100_000L);
        int far=countRequests(requests,coarse);
        if(far!=16||requests.size()!=256)throw new AssertionError("Near work starved coarse reserve or exceeded budget: far="+far+" total="+requests.size());

        // New work at the same level must not keep a nearly prepared visible
        // replacement stuck behind the grid's earlier passes.
        LodTile newTile=store.getOrCreate(13,1,1,1);
        newTile.workPriority=2;coarse.workPriority=1;
        LodTile offscreen=store.getOrCreate(14,-1,1,1);
        offscreen.workPriority=Double.POSITIVE_INFINITY;
        set(manager,LodManager.class,"workLeaves",List.of(fine,coarse,newTile,offscreen));
        requests.clear();
        refill.invoke(manager,100_016L);
        boolean finish=Boolean.getBoolean("neodymium.lod.finishCoarseRefinement");
        int first=countRequests(requests,coarse), second=countRequests(requests,newTile);
        if(first!=(finish?16:0)||second!=(finish?0:16)||countRequests(requests,offscreen)!=0||requests.size()!=256)
            throw new AssertionError("Coarse ordering or reservation invalid: first="+first+" second="+second+" total="+requests.size());
        requests.clear();
        set(manager,LodManager.class,"initialCoverageSeconds",-1d);
        refill.invoke(manager,100_032L);
        if(countRequests(requests,coarse)!=0||countRequests(requests,newTile)!=16||requests.size()!=256)
            throw new AssertionError("Finish-first ordering changed requests before initial coverage");
        System.out.println("PASS: 16 reserved coarse requests, no offscreen admissions, and unchanged initial coverage; finish-first="+finish);
    }

    private static int countRequests(LodLongMap<Long> requests,LodTile coarse){
        int far=0;for(int z=0;z<16;++z)for(int x=0;x<16;++x)
            if(requests.containsKey(LodMath.chunkKey(LodMath.coarseSampleChunk(coarse.level,coarse.tx,x),
                    LodMath.coarseSampleChunk(coarse.level,coarse.tz,z))))++far;
        return far;
    }
}

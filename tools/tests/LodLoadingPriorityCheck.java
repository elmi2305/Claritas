package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.nio.FloatBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.src.*;

/** Exercise real request admission, coverage reserve, projected bounds and split decisions. */
public class LodLoadingPriorityCheck {
    static Object unsafe;static Method allocate;
    static <T> T blank(Class<T> c)throws Exception{return c.cast(allocate.invoke(unsafe,c));}
    static void set(Object o,Class<?> c,String n,Object v)throws Exception{Field f=c.getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
    static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    static LodView lens(double zoom){
        FloatBuffer v=FloatBuffer.allocate(16),p=FloatBuffer.allocate(16);
        for(int i=0;i<16;++i)v.put(i,i%5==0?1:0);
        p.put(0,(float)(.8*zoom));p.put(5,(float)(1.42*zoom));
        LodView view=new LodView();view.update(v,p,1920,1080);return view;
    }
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        require(LodLoadingPriority.nearFirst(0,1)&&LodLoadingPriority.nearFirst(2000,1)&&LodLoadingPriority.nearFirst(65000,1),"Unzoomed play lost outward-from-player priority");
        require(!LodLoadingPriority.nearFirst(0,16)&&!LodLoadingPriority.nearFirst(65000,16),"Zoom focus priority changed");
        require(LodLoadingPriority.priority(700,.8,true)<LodLoadingPriority.priority(100000,0,true),"Far screen centre outranked nearby side");
        require(LodLoadingPriority.priority(700,.8,false)>LodLoadingPriority.priority(100000,0,false),"Satellite focus order changed");
        LodManager manager=blank(LodManager.class);WorldClient world=blank(WorldClient.class);
        IChunkProvider provider=(IChunkProvider)Proxy.newProxyInstance(IChunkProvider.class.getClassLoader(),new Class<?>[]{IChunkProvider.class},(p,m,a)->{
            if(m.getName().equals("provideChunk"))return null;throw new AssertionError("Unexpected world query "+m);
        });
        set(world,World.class,"chunkProvider",provider);set(manager,LodManager.class,"world",world);
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        LodTile nearest=store.getOrCreate(5,1,0,1),next=store.getOrCreate(5,3,0,1),far=store.getOrCreate(13,1,0,1);
        nearest.selectionDistance=512;next.selectionDistance=1536;far.selectionDistance=131072;
        nearest.workPriority=512;next.workPriority=1536;far.workPriority=131072;
        for(int z=0;z<16;z+=2)for(int x=0;x<16;x+=2)far.flags[z*16+x]=(byte)(LodTile.KNOWN|LodTile.CENTER);
        far.known=far.exact=64;
        set(manager,LodManager.class,"store",store);set(manager,LodManager.class,"leaves",List.of(nearest,next,far));
        set(manager,LodManager.class,"workLeaves",List.of(nearest,next,far));set(manager,LodManager.class,"focusLeaves",List.of());
        set(manager,LodManager.class,"mainQueue",new LodFirstArrivals());set(manager,LodManager.class,"ioOutstanding",new AtomicInteger());
        LodLongMap<Long> requests=new LodLongMap<>();set(manager,LodManager.class,"requested",requests);
        set(manager,LodManager.class,"clientSampleCache",new LodClientSampleCache(4096));
        makamys.neodymium.config.Config.lodDistance=16384;
        Method refill=LodManager.class.getDeclaredMethod("requestData",long.class);refill.setAccessible(true);refill.invoke(manager,100000L);
        int first=0,second=0,horizon=0;
        for(int z=0;z<16;++z)for(int x=0;x<16;++x){
            if(requests.containsKey(LodMath.chunkKey(33+x*2,1+z*2)))++first;
            if(requests.containsKey(LodMath.chunkKey(97+x*2,1+z*2)))++second;
            if(requests.containsKey(LodMath.chunkKey(LodMath.coarseSampleChunk(far.level,far.tx,x),
                    LodMath.coarseSampleChunk(far.level,far.tz,z))))++horizon;
        }
        require(requests.size()==256&&first>=192&&horizon>=16&&second<first,"Admission/reserve failed: "+first+"/"+second+"/"+horizon);
        LodView view=lens(1);
        LodTile edge=store.getOrCreate(5,-1,0,1);edge.selectionDistance=0;
        edge.workPriority=LodLoadingPriority.priority(0,view.focusDistance(-512,-16,512,175,128),true);
        requests.clear();set(manager,LodManager.class,"lastRefillMs",0L);
        set(manager,LodManager.class,"leaves",List.of(edge,nearest,next,far));set(manager,LodManager.class,"workLeaves",List.of(edge,nearest,next,far));
        refill.invoke(manager,100008L);int edgeRequests=0;
        for(int z=0;z<16;++z)for(int x=0;x<16;++x)if(requests.containsKey(LodMath.chunkKey(-31+x*2,1+z*2)))++edgeRequests;
        require(edgeRequests>=192,"Actual near refill skipped visible camera-plane edge: "+edgeRequests);
        Random random=new Random(0x686f72697a6f6eL);int samples=0;
        for(int box=0;box<3000;++box){
            double dx=random.nextDouble()*400000-200000,dz=-1000-random.nextDouble()*200000,size=16+random.nextDouble()*Math.min(10000,-dz*.5),y=random.nextDouble()*2200;
            double bound=view.verticalSpanPixels(dx,dz,size,y),lo=Double.POSITIVE_INFINITY,hi=Double.NEGATIVE_INFINITY;
            for(int i=0;i<100;++i){double z=dz+random.nextDouble()*size,h=random.nextDouble()*320;
                double pixel=1080*1.42f*.5*(h-y)/-z;lo=Math.min(lo,pixel);hi=Math.max(hi,pixel);++samples;}
            require(hi-lo<=bound+1e-7,"Projected height box underbounded interior");
        }
        require(Double.isInfinite(view.verticalSpanPixels(0,-10,20,175)),"Eye-crossing box reduced detail");
        double band=view.verticalSpanPixels(0,-131072,8192,175);
        double fine=284.7673435;
        require(LodLoadingPriority.horizonQuality(fine,band,122880,0)<fine,"Thin horizon kept excessive horizontal detail");
        require(LodLoadingPriority.horizonQuality(fine,lens(64).verticalSpanPixels(0,-131072,8192,175),122880,0)==fine,"Zoom failed to restore horizon detail");
        require(LodLoadingPriority.horizonQuality(fine,0,1024,0)==fine&&LodLoadingPriority.horizonQuality(fine,0,122880,65000)==fine,"Nearby/satellite detail changed");
        set(manager,LodManager.class,"view",view);set(manager,LodManager.class,"horizon",new TerrainHorizon());set(manager,LodManager.class,"camY",175d);
        set(manager,LodManager.class,"selectionFarQuality",fine);set(manager,LodManager.class,"selectionQuality",512d);
        LodLongSet splits=new LodLongSet();long key=LodMath.tileKey(9,0,-16);splits.add(key);set(manager,LodManager.class,"splitTiles",splits);
        set(manager,LodManager.class,"blockedRefinement",new LodLongSet());
        Method split=LodManager.class.getDeclaredMethod("shouldSplit",int.class,int.class,int.class,double.class);split.setAccessible(true);
        require(!(Boolean)split.invoke(manager,9,0,-16,122880d),"Actual thin horizon selector ignored pixel policy");
        splits.add(key);set(manager,LodManager.class,"view",lens(64));
        require((Boolean)split.invoke(manager,9,0,-16,122880d),"Actual zoom selector did not recover fine detail");
        System.out.println("PASS: nearest tile gets "+first+"/256 requests beyond old 384-block band; horizon retains "+horizon+"; "+samples+" projected interior samples enclosed; actual selector restores zoom detail");
    }
}

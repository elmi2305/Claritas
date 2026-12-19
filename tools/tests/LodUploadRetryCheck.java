package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Actual result drain/scheduler under failed admission: retain finished data and bound the queue. */
public class LodUploadRetryCheck {
    static Object unsafe;static Method allocate;
    static <T> T blank(Class<T> c)throws Exception{return c.cast(allocate.invoke(unsafe,c));}
    static Field field(Class<?> c,String name)throws Exception{Field f=c.getDeclaredField(name);f.setAccessible(true);return f;}
    static void set(Object o,String name,Object value)throws Exception{field(o.getClass(),name).set(o,value);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        LodManager manager=blank(LodManager.class);LodGpu gpu=blank(LodGpu.class);set(gpu,"drawState",new LodGpuDrawState());int cap=256;
        set(manager,"interFrameWorkLimit",Long.MAX_VALUE);
        LodGpu.Page page=new LodGpu.Page(0,cap,0,0);page.ranges.allocate(64);set(gpu,"pages",new ArrayList<>(List.of(page)));set(gpu,"capacity",cap);set(gpu,"used",64);
        LodTile tile=new LodTile(0,0,0);tile.gpuPage=0;tile.gpuFirstVertex=0;tile.gpuVertexCount=64;tile.meshPending=true;tile.meshInputVersion=1;
        tile.gpuResidentIndex=0;set(gpu,"resident",new ArrayList<>(List.of(tile)));
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);store.tiles.put(tile.key,tile);set(manager,"store",store);set(manager,"gpu",gpu);set(manager,"gpuReady",true);
        LodLongSet selected=new LodLongSet();selected.add(tile.key);set(manager,"generationLeaves",selected);set(manager,"drawTileKeys",new LodLongSet());set(manager,"blockedRefinement",new LodLongSet());
        LodLongSet previews=new LodLongSet();set(manager,"loadingMeshTiles",previews);set(manager,"loadingPreviewWork",Collections.emptyList());
        ConcurrentLinkedQueue<LodMesher.Result> queue=new ConcurrentLinkedQueue<>();set(manager,"meshResults",queue);
        AtomicInteger inFlight=new AtomicInteger(1);set(manager,"meshInFlight",inFlight);
        LodMesher.Input input=blank(LodMesher.Input.class);set(input,"key",tile.key);set(input,"version",1);
        LodMesher.PayloadPool pool = new LodMesher.PayloadPool();
        int vertices = 260;
        byte[] payload = pool.borrow(vertices * LodMesher.VERTEX_BYTES);
        LodMesher.Result result=new LodMesher.Result(input,payload,vertices,0,10);
        set(result,"dataLength",vertices * LodMesher.VERTEX_BYTES);
        set(result,"payloadOwner",pool);
        long budget=((Number)makamys.neodymium.renderer.GpuMemoryLedger.snapshot().get("budgetBytes")).longValue();
        if(!makamys.neodymium.renderer.GpuMemoryLedger.reserve(makamys.neodymium.renderer.GpuMemoryLedger.Kind.NATIVE_VERTEX,budget))
            throw new AssertionError("Could not occupy shared budget");
        try{
        Method drain=LodManager.class.getDeclaredMethod("processMeshResults");drain.setAccessible(true);
        drain.invoke(manager); // Initialize the work-budget classes before timing a real drain.
        queue.add(result);
        drain.invoke(manager);
        if(queue.size()!=1||queue.peek()!=result||!tile.meshPending||gpu.deferredUploads!=1||tile.gpuFirstVertex!=0||tile.gpuVertexCount!=64)
            throw new AssertionError("Rejected upload state: queued="+queue.size()+", pending="+tile.meshPending
                    +", deferrals="+gpu.deferredUploads+", first="+tile.gpuFirstVertex+", vertices="+tile.gpuVertexCount);
        if(pool.borrow(vertices * LodMesher.VERTEX_BYTES)==payload)throw new AssertionError("Awaiting upload released its bytes to another worker");
        drain.invoke(manager);if(gpu.deferredUploads!=1)throw new AssertionError("Upload retry ignored its cooldown");
        set(manager,"workLeaves",Collections.singletonList(tile));set(manager,"meshInputsNeedWork",true);
        Method request=LodManager.class.getDeclaredMethod("requestMeshes",long.class);request.setAccessible(true);request.invoke(manager,50_000L);
        if(queue.peek()!=result||!tile.meshPending||inFlight.get()!=1)
            throw new AssertionError("Finished pending upload was rebuilt");
        set(manager,"nextGpuUploadRetryNanos",0L);set(manager,"anchorX",16);drain.invoke(manager);
        if(!queue.isEmpty()||tile.meshPending||inFlight.get()!=0)throw new AssertionError("Stale origin did not release retained result and slot");
        if(pool.borrow(vertices * LodMesher.VERTEX_BYTES)!=payload)throw new AssertionError("Stale origin did not release its payload");
        for(int i=0;i<48;++i)queue.add(result);
        inFlight.set(48);set(manager,"meshInputsNeedWork",true);request.invoke(manager,50_000L);
        if(tile.meshPending||queue.size()!=48)throw new AssertionError("Completed-result backlog did not stop new meshing");
        } finally {
            makamys.neodymium.renderer.GpuMemoryLedger.change(makamys.neodymium.renderer.GpuMemoryLedger.Kind.NATIVE_VERTEX,-budget);
        }
        LodLongSet splits=new LodLongSet();set(manager,"splitTiles",splits);set(manager,"generationLeaves",new LodLongSet());
        makamys.neodymium.config.Config.lodDistance=16384;LodTile parent=new LodTile(2,-1,0);
        for(int level=2;level<=14;++level)splits.add(LodMath.tileKey(level,-1,0));
        Method needed=LodManager.class.getDeclaredMethod("neededMeshResult",LodTile.class);needed.setAccessible(true);
        Method pinned=LodManager.class.getDeclaredMethod("gpuMeshPinned",LodTile.class);pinned.setAccessible(true);
        if((boolean)needed.invoke(manager,parent))throw new AssertionError("Unwanted coarse preview retained for upload");
        if((boolean)pinned.invoke(manager,parent))throw new AssertionError("Inactive mesh remained pinned");
        LodLongSet drawn=new LodLongSet();drawn.add(parent.key);set(manager,"drawTileKeys",drawn);
        if(!(boolean)needed.invoke(manager,parent))throw new AssertionError("Still-published detailed geometry discarded");
        if(!(boolean)pinned.invoke(manager,parent))throw new AssertionError("Pressure can remove published fallback");
        drawn.clear();
        splits.remove(LodMath.tileKey(8,-1,0));
        if((boolean)needed.invoke(manager,parent))throw new AssertionError("Stale descendant split retained obsolete result");
        previews.add(parent.key);
        if(!(boolean)needed.invoke(manager,parent))throw new AssertionError("Useful intermediate coverage was discarded before upload");
        if(!(boolean)pinned.invoke(manager,parent))throw new AssertionError("Pressure can remove current preview");
        previews.clear();
        if((boolean)needed.invoke(manager,parent))throw new AssertionError("Obsolete intermediate coverage was retained for upload");
        System.out.println("PASS: rejected upload retains result/mesh/pending state; cooldown avoids hot retry; stale origin releases it; 48 completed results stop meshing");
    }
}

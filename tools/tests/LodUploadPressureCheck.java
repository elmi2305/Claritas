package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;
import makamys.neodymium.renderer.GpuMemoryLedger;

/** Real upload rejection must retain the currently published mesh, without a GL context. */
public class LodUploadPressureCheck {
    static Object unsafe;
    static Method instance;
    static <T> T blank(Class<T> type)throws Exception{return type.cast(instance.invoke(unsafe,type));}
    static void set(Object target,String name,Object value)throws Exception{
        Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);f.set(target,value);
    }
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        unsafe=f.get(null);instance=u.getMethod("allocateInstance",Class.class);
        LodGpu gpu=blank(LodGpu.class);set(gpu,"drawState",new LodGpuDrawState());int capacity=256,oldCount=64;
        LodGpu.Page page=new LodGpu.Page(0,capacity,0,0);page.ranges.allocate(oldCount);
        List<LodGpu.Page> pages=new ArrayList<>();pages.add(page);set(gpu,"pages",pages);
        set(gpu,"capacity",capacity);set(gpu,"used",oldCount);
        LodTile tile=new LodTile(0,0,0);tile.gpuPage=0;tile.gpuFirstVertex=0;tile.gpuVertexCount=oldCount;
        tile.gpuResidentIndex=0;set(gpu,"resident",new ArrayList<>(List.of(tile)));
        tile.gpuAnchorX=123;tile.gpuAnchorZ=-456;tile.meshMinY=12;tile.meshMaxY=98;
        tile.gpuFaceCounts=new int[]{64};tile.gpuBounds=new float[]{1,2,3,4,5,6};tile.gpuLayoutRevision=9;
        int[] faces=tile.gpuFaceCounts;float[] bounds=tile.gpuBounds;
        LodMesher.Input input=blank(LodMesher.Input.class);
        LodMesher.Result tooLarge=new LodMesher.Result(input,new byte[0],Integer.MAX_VALUE,3,4);
        boolean rejectedTooLarge=false;
        try{gpu.upload(tile,tooLarge);}catch(LodGpu.UploadFault expected){rejectedTooLarge=true;}
        if(!rejectedTooLarge)throw new AssertionError("Impossible allocation accepted");
        if(tile.gpuPage!=0||tile.gpuFirstVertex!=0||tile.gpuVertexCount!=oldCount||tile.gpuAnchorX!=123||tile.gpuAnchorZ!=-456
                ||tile.meshMinY!=12||tile.meshMaxY!=98||tile.gpuFaceCounts!=faces||tile.gpuBounds!=bounds||tile.gpuLayoutRevision!=9)
            throw new AssertionError("Rejected replacement damaged published geometry");
        if(gpu.usedBytes()!=oldCount*(long)LodMesher.VERTEX_BYTES||page.ranges.used()!=oldCount||page.ranges.largestFree()!=capacity-oldCount||gpu.deferredUploads!=0)
            throw new AssertionError("Rejected replacement changed allocation bookkeeping");
        long budget=((Number)GpuMemoryLedger.snapshot().get("budgetBytes")).longValue();
        if(!GpuMemoryLedger.reserve(GpuMemoryLedger.Kind.NATIVE_VERTEX,budget))throw new AssertionError("Could not occupy shared budget");
        if(gpu.upload(tile,new LodMesher.Result(input,new byte[260*LodMesher.VERTEX_BYTES],260,3,4))||tile.gpuFirstVertex!=0||tile.gpuVertexCount!=oldCount
                ||tile.gpuLayoutRevision!=9||tile.gpuBounds!=bounds||gpu.deferredUploads!=1||gpu.usedBytes()!=oldCount*(long)LodMesher.VERTEX_BYTES)
            throw new AssertionError("Budget-rejected growth damaged the old mesh");
        page.ranges.allocate(64);page.ranges.allocate(64);page.ranges.release(64,64);set(gpu,"used",128);set(gpu,"optimize",true);
        LodTile second=new LodTile(0,1,0);second.gpuPage=0;second.gpuFirstVertex=128;second.gpuVertexCount=64;
        second.gpuResidentIndex=1;set(gpu,"resident",new ArrayList<>(List.of(tile,second)));
        if(gpu.upload(tile,new LodMesher.Result(input,new byte[96*LodMesher.VERTEX_BYTES],96,3,4))||tile.gpuFirstVertex!=0||second.gpuFirstVertex!=128
                ||page.ranges.used()!=128||page.ranges.largestFree()!=64||tile.gpuLayoutRevision!=9||gpu.compactions!=0||gpu.deferredUploads!=2)
            throw new AssertionError("Denied page compaction mutated either live range");
        second.height[0]=123;second.known=second.exact=256;second.meshInputVersion=second.meshedVersion=7;
        second.meshGood=second.meshComplete=true;
        gpu.reclaimInactiveMeshes(96,System.nanoTime()+20_000_000L,t->t==tile);
        if(second.hasMesh()||second.gpuResidentIndex!=-1||second.meshedVersion!=-1||second.meshGood||second.meshComplete
                ||second.height[0]!=123||!second.isCompleteFor()||second.meshInputVersion!=7
                ||tile.gpuFirstVertex!=0||tile.gpuLayoutRevision!=9||page.ranges.largestFree()!=192
                ||gpu.reclaimedMeshes!=1||gpu.reclaimedMeshBytes!=64L*LodMesher.VERTEX_BYTES)
            throw new AssertionError("Pressure did not reclaim exactly the inactive range while keeping terrain data");
        GpuMemoryLedger.change(GpuMemoryLedger.Kind.NATIVE_VERTEX,-budget);
        LodMesher.Result empty=new LodMesher.Result(input,new byte[0],0,3,4);
        if(!gpu.upload(tile,empty)||tile.gpuFirstVertex!=Integer.MAX_VALUE||tile.gpuVertexCount!=0||gpu.usedBytes()!=0
                ||tile.gpuPage!=-1||pages.get(0)!=null||page.ranges.used()!=0||page.ranges.largestFree()!=capacity||tile.gpuLayoutRevision!=10)
            throw new AssertionError("Empty replacement did not retire old storage exactly once");
        System.out.println("PASS: upload rejection retains live geometry; pressure frees inactive vertices and keeps exact terrain; empty replacement retires its page once");
    }
}

package makamys.neodymium.mixin;
import java.lang.reflect.*;
import java.util.*;
import makamys.neodymium.Neodymium;
import makamys.neodymium.renderer.*;
import net.minecraft.src.Chunk;

/** A compiled CPU section cannot mask LOD or prove an occluder before all GPU passes arrive. */
public class NativeGpuProofCheck {
    static final class Section extends MixinWorldRenderer {
        @Override public void updateInFrustum(net.minecraft.src.ICamera camera){throw new AssertionError("Unexpected frustum query");}
    }
    static Object unsafe;static Method instance;
    static <T> T blank(Class<T> type)throws Exception{return type.cast(instance.invoke(unsafe,type));}
    static void set(Object target,Class<?> owner,String name,Object value)throws Exception{Field f=owner.getDeclaredField(name);f.setAccessible(true);f.set(target,value);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        unsafe=f.get(null);instance=u.getMethod("allocateInstance",Class.class);
        NeoRenderer previous=Neodymium.renderer,renderer=blank(NeoRenderer.class);renderer.hasInited=true;Neodymium.renderer=renderer;
        try{
            if(!Neodymium.isActive())throw new AssertionError("Native renderer not active in fixture");
            Section section=blank(Section.class);Chunk chunk=blank(Chunk.class);ChunkMesh mesh=blank(ChunkMesh.class);
            set(section,MixinWorldRenderer.class,"isInitialized",true);set(section,MixinWorldRenderer.class,"claritas$compiledVersion",1L);
            set(section,MixinWorldRenderer.class,"claritas$compiledChunk",chunk);set(section,MixinWorldRenderer.class,"claritas$publishedMeshes",new ChunkMesh[]{mesh,null,null,null});
            mesh.polygonCount=1;
            mesh.gpuStatus=Mesh.GPUStatus.UNSENT;
            if(section.claritas$drawable(chunk))throw new AssertionError("CPU-only section proved native coverage");
            mesh.gpuStatus=Mesh.GPUStatus.SENT;
            if(!section.claritas$drawable(chunk))throw new AssertionError("Uploaded section rejected");
            mesh.gpuStatus=Mesh.GPUStatus.PENDING_DELETE;
            if(section.claritas$drawable(chunk))throw new AssertionError("Retired section proved native coverage");
            mesh.gpuStatus=Mesh.GPUStatus.UNSENT;mesh.polygonCount=0;
            if(!section.claritas$drawable(chunk))throw new AssertionError("Empty mesh placeholder rejected");
            set(section,MixinWorldRenderer.class,"claritas$publishedMeshes",new ChunkMesh[4]);
            if(!section.claritas$drawable(chunk))throw new AssertionError("Empty compiled section rejected");
            if(section.claritas$drawable(blank(Chunk.class)))throw new AssertionError("Wrong chunk identity accepted");
            Set<Mesh> pending=new LinkedHashSet<>();pending.add(mesh);set(renderer,NeoRenderer.class,"deferredNativeMeshes",pending);
            set(mesh,Mesh.class,"x",-3);set(mesh,Mesh.class,"z",2);
            if(renderer.hasPendingGpuColumnNear(-1,2)||!renderer.hasPendingGpuColumnNear(-2,2)||renderer.pendingGpuUploads()!=1)
                throw new AssertionError("Deferred native boundary ownership is incorrect");
            for(int sectionY:new int[]{3,4,5,6,15}){
                set(mesh,Mesh.class,"y",sectionY);boolean expected=sectionY>=3&&sectionY<=5;
                if(renderer.hasPendingGpuColumnNear(-2,2,64,80)!=expected)throw new AssertionError("Deferred GPU vertical boundary differs at "+sectionY);
            }
            set(mesh,Mesh.class,"x",2);set(mesh,Mesh.class,"z",0);set(mesh,Mesh.class,"y",4);
            if(renderer.hasPendingGpuColumnNear(8,0,60,90)||!renderer.hasPendingGpuVolume(-2,9,-2,1,60,90))
                throw new AssertionError("Deferred entering face outside proof ring was not protected");
            pending.clear();if(renderer.hasPendingGpuColumnNear(-2,2)||renderer.pendingGpuUploads()!=0)throw new AssertionError("Cancelled upload still blocks ownership");
            System.out.println("PASS: native coverage requires uploaded passes, rejects pending/retired storage and wrong chunk identity, accepts genuinely empty sections");
        }finally{Neodymium.renderer=previous;}
    }
}

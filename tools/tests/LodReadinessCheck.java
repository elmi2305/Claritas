package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.nio.FloatBuffer;
import java.util.List;
import makamys.neodymium.config.Config;

/** Exercise the real readiness predicate without constructing a world or GL resources. */
public class LodReadinessCheck {
    static LodManager manager;
    static void set(String name,Object value)throws Exception{
        Field field=LodManager.class.getDeclaredField(name);field.setAccessible(true);field.set(manager,value);
    }
    static void expect(boolean ready,String message){if(LodManager.visualReady()!=ready)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        Class<?> unsafeClass=Class.forName("sun.misc.Unsafe");Field field=unsafeClass.getDeclaredField("theUnsafe");field.setAccessible(true);
        Object unsafe=field.get(null);Method allocate=unsafeClass.getMethod("allocateInstance",Class.class);
        manager=(LodManager)allocate.invoke(unsafe,LodManager.class);set("instance",manager);
        Config.lodDistance=32;set("gpuReady",true);set("coverage",512f);set("lastSelectMs",1L);set("selectedViewRevision",0L);
        LodView view=new LodView();set("view",view);
        // A job may be active while the already published geometry meets the same demand.
        set("selectionBuild",allocate.invoke(unsafe,Class.forName("makamys.neodymium.lod.LodManager$SelectionBuild")));
        LodTile tile=new LodTile(0,0,0);tile.known=tile.exact=256;tile.gpuFirstVertex=0;tile.gpuVertexCount=4;
        tile.meshGood=tile.meshComplete=true;tile.meshedVersion=tile.meshInputVersion=7;set("leaves",List.of(tile));
        expect(true,"Complete published scene blocked by maintenance");
        set("loadingCoverage",true);expect(false,"Intermediate coverage was counted as final readiness");
        set("loadingCoverage",false);set("selectedLoadingCoverage",true);expect(false,"Coarse selection was counted as the final published target");
        set("selectedLoadingCoverage",false);expect(true,"Final selection remained blocked after intermediate coverage");
        makamys.neodymium.renderer.NeoRenderer previous=makamys.neodymium.Neodymium.renderer;
        makamys.neodymium.renderer.NeoRenderer renderer=(makamys.neodymium.renderer.NeoRenderer)allocate.invoke(unsafe,makamys.neodymium.renderer.NeoRenderer.class);
        renderer.hasInited=true;java.util.Set<makamys.neodymium.renderer.Mesh> pending=new java.util.LinkedHashSet<>();
        pending.add((makamys.neodymium.renderer.Mesh)allocate.invoke(unsafe,makamys.neodymium.renderer.ChunkMesh.class));
        field=makamys.neodymium.renderer.NeoRenderer.class.getDeclaredField("deferredNativeMeshes");field.setAccessible(true);field.set(renderer,pending);
        makamys.neodymium.Neodymium.renderer=renderer;
        try{expect(false,"Pending native GPU geometry accepted");pending.clear();expect(true,"Recovered native GPU geometry rejected");}
        finally{makamys.neodymium.Neodymium.renderer=previous;}
        set("refinementFrontierPending",true);expect(false,"Coarse frontier accepted as final requested detail");set("refinementFrontierPending",false);
        tile.meshInputVersion=8;expect(true,"Material refresh erased completed geometry");
        tile.meshComplete=false;expect(false,"Partial GPU mesh accepted");tile.meshComplete=true;
        tile.meshGood=false;expect(false,"Bad GPU mesh accepted");tile.meshGood=true;
        tile.exact=255;expect(false,"Incomplete sample accepted");tile.exact=256;
        tile.gpuFirstVertex=-1;expect(false,"Missing GPU mesh accepted");tile.gpuFirstVertex=0;
        set("coverage",511f);expect(false,"Incomplete radius accepted");set("coverage",512f);
        set("camX",.01);expect(false,"Unpublished position accepted");set("camX",0d);
        FloatBuffer matrix=FloatBuffer.allocate(16),projection=FloatBuffer.allocate(16);
        for(int i=0;i<16;++i)matrix.put(i,i%5==0?1:0);
        projection.put(0,2);projection.put(5,2);projection.put(10,-1.01f);projection.put(11,-1);projection.put(14,-16);
        view.update(matrix,projection,1920,1080);expect(false,"Unpublished view accepted");set("selectedViewRevision",view.revision());expect(true,"Published view rejected");
        projection.put(5,20);view.update(matrix,projection,1920,1080);expect(false,"Unpublished zoom accepted");set("selectedViewRevision",view.revision());
        for(String[] names:new String[][]{{"nativeOwnershipRevision","selectedOwnershipRevision"},{"horizonPolicyRevision","selectedHorizonPolicyRevision"},{"nativeCoverageRevision","selectedNativeCoverageRevision"},{"drawPromotionRevision","selectedDrawPromotionRevision"}}){
            set(names[0],1L);expect(false,"Unpublished "+names[0]+" accepted");set(names[1],1L);expect(true,"Published "+names[0]+" rejected");
        }
        tile.covered=true;tile.gpuFirstVertex=-1;tile.meshComplete=false;expect(true,"Native coverage rejected");
        set("nativeCoverageRevision",2L);expect(false,"New water coverage accepted before publication");set("selectedNativeCoverageRevision",2L);
        tile.covered=false;expect(false,"New water coverage accepted without mesh");
        set("instance",null);
        System.out.println("PASS: complete published demand remains ready during maintenance; partial meshes, radius, pose, lens, native ownership, lost occluders and fine-mesh promotions block readiness");
    }
}

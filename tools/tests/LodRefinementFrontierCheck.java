package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.nio.FloatBuffer;

/** Exercise actual split decisions as coarse data becomes complete, without a game/GL context. */
public class LodRefinementFrontierCheck {
    static LodManager manager;
    static void set(String name,Object value)throws Exception{Field f=LodManager.class.getDeclaredField(name);f.setAccessible(true);f.set(manager,value);}
    static boolean frontier()throws Exception{Field f=LodManager.class.getDeclaredField("refinementFrontierPending");f.setAccessible(true);return f.getBoolean(manager);}
    public static void main(String[] args)throws Exception{
        System.setProperty("neodymium.lod.slicedSelection","true");
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        manager=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(f.get(null),LodManager.class);
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);LodLongSet splits=new LodLongSet();
        set("store",store);set("splitTiles",splits);set("blockedRefinement",new LodLongSet());set("view",new LodView());set("horizon",new TerrainHorizon());
        set("selectionQuality",128d);set("selectionFarQuality",128d);set("nearOne",300d);set("nearTwo",450d);set("nearFour",600d);
        Method split=LodManager.class.getDeclaredMethod("shouldSplit",int.class,int.class,int.class,double.class);split.setAccessible(true);
        long key=LodMath.tileKey(4,2,0);
        if((Boolean)split.invoke(manager,4,2,0,512d)||!frontier()||splits.contains(key))throw new AssertionError("Unknown parent expanded immediately");
        LodTile parent=new LodTile(4,2,0);parent.known=256;store.tiles.put(key,parent);set("refinementFrontierPending",false);
        if((Boolean)split.invoke(manager,4,2,0,512d)||!frontier())throw new AssertionError("Provisional data advanced the frontier");
        parent.exact=256;set("refinementFrontierPending",false);
        if(!(Boolean)split.invoke(manager,4,2,0,512d)||frontier())throw new AssertionError("Exact parent data waited for an unwanted GPU preview");
        parent.gpuFirstVertex=0;parent.gpuVertexCount=4;parent.meshGood=true;parent.meshedVersion=0;set("refinementFrontierPending",false);
        if(!(Boolean)split.invoke(manager,4,2,0,512d)||frontier())throw new AssertionError("Incomplete GPU preview delayed exact-data refinement");
        parent.meshComplete=true;set("refinementFrontierPending",false);
        if(!(Boolean)split.invoke(manager,4,2,0,512d)||frontier()||!splits.contains(key))throw new AssertionError("Complete parent did not resume original refinement");
        store.tiles.remove(key);
        if(!(Boolean)split.invoke(manager,4,2,0,512d))throw new AssertionError("Previously refined branch collapsed after parent eviction");
        LodTile nativeParent=new LodTile(3,4,0);nativeParent.known=nativeParent.exact=256;nativeParent.covered=true;store.tiles.put(nativeParent.key,nativeParent);
        if(!(Boolean)split.invoke(manager,3,4,0,512d))throw new AssertionError("Complete native coverage blocked refinement waiting for a redundant LOD mesh");
        set("refinementFrontierPending",false);
        if(!(Boolean)split.invoke(manager,4,0,0,0d)||frontier())throw new AssertionError("Native handoff detail delayed by coarse loading");
        set("camY",128d);set("refinementFrontierPending",false);
        if((Boolean)split.invoke(manager,14,0,0,0d)||!frontier())throw new AssertionError("Surface descent skipped a huge unknown coverage parent merely because the eye is inside its footprint");
        set("refinementFrontierPending",false);
        if((Boolean)split.invoke(manager,5,0,0,0d)||!frontier())throw new AssertionError("Unknown 512-block coverage parent expanded before establishing its fallback");
        LodTile transitionParent=new LodTile(5,0,0);transitionParent.known=transitionParent.exact=256;
        transitionParent.gpuFirstVertex=0;transitionParent.gpuVertexCount=4;transitionParent.meshGood=transitionParent.meshComplete=true;transitionParent.meshedVersion=0;
        store.tiles.put(transitionParent.key,transitionParent);set("refinementFrontierPending",false);
        if(!(Boolean)split.invoke(manager,5,0,0,0d)||frontier())throw new AssertionError("Completed descent parent did not release its finer children");
        set("camY",65536d);set("refinementFrontierPending",false);
        if((Boolean)split.invoke(manager,14,0,0,0d)||!frontier())throw new AssertionError("Satellite camera bypassed coarse coverage because of horizontal proximity");
        set("camY",68d);TerrainHorizon wall=new TerrainHorizon();wall.reset(0,68,0);wall.add(64,-64,128,0,240);set("horizon",wall);
        if(!wall.hidden(512,0,256,0,320))throw new AssertionError("Invalid whole-world occlusion fixture");
        set("refinementFrontierPending",false);
        if((Boolean)split.invoke(manager,4,2,0,512d)||frontier()||splits.contains(key))throw new AssertionError("Fully hidden world envelope kept refining");
        FloatBuffer matrix=FloatBuffer.allocate(16),projection=FloatBuffer.allocate(16);
        matrix.put(0,1);matrix.put(5,1);matrix.put(10,1);matrix.put(15,1);
        projection.put(0,2);projection.put(5,2);
        LodView away=new LodView();away.update(matrix,projection,1920,1080);
        if(away.visible(512,0,256,68))throw new AssertionError("Background occlusion fixture is inside the viewport");
        set("view",away);splits.add(key);set("refinementFrontierPending",false);
        if((Boolean)split.invoke(manager,4,2,0,512d)||frontier()||splits.contains(key))throw new AssertionError("Proven occluded background kept refining until viewed");
        wall.reset(0,68,0);store.tiles.put(key,parent);set("refinementFrontierPending",false);
        if(!(Boolean)split.invoke(manager,4,2,0,512d)||frontier())throw new AssertionError("Lost occluder did not restore visible refinement");
        System.out.println("PASS: staged refinement, native handoff and satellite distance; opaque world-envelope occlusion stops visible and background demand, and losing its proof restores detail");
    }
}

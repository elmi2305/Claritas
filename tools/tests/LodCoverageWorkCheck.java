package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.util.List;

/** Initial coverage must reach useful visible sizes without generating discarded ancestors or hidden tiles. */
public final class LodCoverageWorkCheck {
    static LodManager manager;
    static void set(String name,Object value)throws Exception{
        Field f=LodManager.class.getDeclaredField(name);f.setAccessible(true);f.set(manager,value);
    }
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        manager=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(f.get(null),LodManager.class);
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        set("store",store);set("horizon",new TerrainHorizon());set("splitTiles",new LodLongSet());set("blockedRefinement",new LodLongSet());
        set("view",LodProjectionConeCheck.camera(0,60,1));set("camY",2000d);set("selectionFarQuality",LodView.REFERENCE_FOCAL/8);
        set("nearOne",512d);set("nearTwo",768d);set("nearFour",1024d);
        Method split=LodManager.class.getDeclaredMethod("shouldSplit",int.class,int.class,int.class,double.class,boolean.class);split.setAccessible(true);
        if(!(boolean)split.invoke(manager,10,0,0,0d,true))throw new AssertionError("Initial useful visible terrain still waits for an unshowable ancestor");
        set("splitTiles",new LodLongSet());set("blockedRefinement",new LodLongSet());
        if((boolean)split.invoke(manager,10,0,0,0d,false))throw new AssertionError("Normal final refinement lost its bounded frontier");
        set("camY",175d);set("view",LodProjectionConeCheck.camera(0,4,1));
        if(!(boolean)split.invoke(manager,1,0,0,0d,true))throw new AssertionError("Initial nearby detail band was reduced");

        Method configure=LodManager.class.getDeclaredMethod("configureSelection");configure.setAccessible(true);
        Field zoom=LodZoom.class.getDeclaredField("current");zoom.setAccessible(true);
        Field farQuality=LodManager.class.getDeclaredField("selectionFarQuality");farQuality.setAccessible(true);
        int originalQuality=makamys.neodymium.config.Config.lodQuality;
        try {
            zoom.setDouble(null,16);makamys.neodymium.config.Config.lodQuality=512;
            set("view",LodProjectionConeCheck.camera(0,.25,16));set("loadingCoverage",true);configure.invoke(manager);
            double preview=farQuality.getDouble(manager);
            if(preview!=LodView.REFERENCE_FOCAL/8)throw new AssertionError("Low horizon bypassed the bounded preview");
            set("loadingCoverage",false);configure.invoke(manager);
            if(farQuality.getDouble(manager)<=preview)throw new AssertionError("Zoom preview did not restore configured detail");
            set("camY",131072d);set("loadingCoverage",true);configure.invoke(manager);
            if(farQuality.getDouble(manager)==preview)throw new AssertionError("Satellite zoom no longer uses direct final demand");
        }finally{zoom.setDouble(null,1);makamys.neodymium.config.Config.lodQuality=originalQuality;}

        // An attempted off-view request would dereference the deliberately absent
        // requested map/world. Keeping it loaded and incomplete exercises admission,
        // rather than accidentally skipping it because its data/region is missing.
        LodTile hidden=store.getOrCreate(4,100,100,0);hidden.workPriority=Double.POSITIVE_INFINITY;
        set("leaves",List.of(hidden));set("workLeaves",List.of(hidden));set("focusLeaves",List.of());
        Method passes=LodManager.class.getDeclaredMethod("requestDataPasses",long.class,int[].class,boolean.class,boolean.class,boolean.class,int.class,int.class);
        passes.setAccessible(true);set("loadingCoverage",true);
        int[] budget={8,0};passes.invoke(manager,0L,budget,false,false,false,0,-1);
        if(budget[0]!=8)throw new AssertionError("Initial coverage spent requests on hidden terrain");
        set("loadingCoverage",false);
        boolean resumed=false;
        try{passes.invoke(manager,0L,budget,false,false,false,0,-1);}
        catch(InvocationTargetException expected){if(expected.getCause() instanceof NullPointerException)resumed=true;else throw expected;}
        if(!resumed)throw new AssertionError("Off-view background work did not resume after initial coverage");
        System.out.println("PASS: bounded low-zoom preview restores final detail, retains the satellite policy and resumes deferred off-view seed work");
    }
}

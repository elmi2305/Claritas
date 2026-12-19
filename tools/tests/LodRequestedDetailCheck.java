package makamys.neodymium.lod;

import java.lang.reflect.*;

/** Exercise the actual admission rule: exact requested children, never an unwanted parent slab. */
public class LodRequestedDetailCheck {
    static LodManager manager;static LodStore store;static LodLongSet splits,blocked,previews;static Method ready;
    static final java.util.List<LodTile> fallbackRequests=new java.util.ArrayList<>();
    static void set(String name,Object value)throws Exception{Field f=LodManager.class.getDeclaredField(name);f.setAccessible(true);f.set(manager,value);}
    static LodTile tile(int level,int x,int z,boolean complete){
        LodTile t=store.getOrCreate(level,x,z,0);t.known=t.exact=256;t.gpuFirstVertex=0;t.gpuVertexCount=4;
        t.meshedVersion=0;t.meshGood=true;t.meshComplete=complete;return t;
    }
    static LodDrawSelection<LodTile> build(){
        fallbackRequests.clear();
        LodDrawSelection<LodTile> b=new LodDrawSelection<>(-32,-32,128,2,-1,-1,-1,-1,new LodDrawSelection.Access<>(){
            public LodTile get(int l,int x,int z){return store.tiles.get(LodMath.tileKey(l,x,z));}
            public boolean split(int l,int x,int z){return splits.contains(LodMath.tileKey(l,x,z));}
            public boolean ready(LodTile t){try{return (boolean)ready.invoke(manager,t);}catch(Exception e){throw new RuntimeException(e);}}
            public boolean drawable(LodTile t){return true;}
            public boolean provisional(LodTile t){return false;}
            public boolean mostlyKnown(LodTile t){return true;}
            public void touch(LodTile t){}
            public boolean partialCoverage(){return true;}
            public boolean cachedChildren(){return true;}
            public void requestFallback(LodTile tile){if(previews.contains(tile.key))fallbackRequests.add(tile);}
        });
        while(!b.step(Long.MAX_VALUE,1)){}return b;
    }
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field singleton=u.getDeclaredField("theUnsafe");singleton.setAccessible(true);
        manager=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(singleton.get(null),LodManager.class);
        store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);splits=new LodLongSet();blocked=new LodLongSet();
        previews=new LodLongSet();set("loadingMeshTiles",previews);set("splitTiles",splits);set("blockedRefinement",blocked);
        LodLongSet published=new LodLongSet();set("drawTileKeys",published);
        ready=LodManager.class.getDeclaredMethod("detailReady",LodTile.class);ready.setAccessible(true);
        LodTile parent=tile(2,-1,-1,true);splits.add(parent.key);LodTile missing=null;
        for(int x=0;x<2;++x)for(int z=0;z<2;++z){LodTile child=tile(1,-2+x,-2+z,x+z<2);if(x+z==2)missing=child;}
        LodDrawSelection<LodTile> b=build();
        if(b.draws.size()!=3||b.draws.contains(parent)||b.draws.contains(missing))throw new AssertionError("Coarse/provisional slab replaced useful ready children");
        missing.meshComplete=true;b=build();if(b.draws.size()!=4||b.draws.contains(parent))throw new AssertionError("Completed requested children did not appear");
        splits.clear();blocked.add(parent.key);b=build();if(b.draws.contains(parent)||b.draws.size()!=4)throw new AssertionError("A blocked refinement parent was displayed");
        blocked.clear();b=build();if(b.draws.size()!=1||b.draws.get(0)!=parent)throw new AssertionError("Legitimate final coarse detail was suppressed");
        parent.wasPublished=true;splits.add(parent.key);missing.meshComplete=false;b=build();
        if(!b.draws.contains(parent)||b.draws.size()!=4||b.fallbackMasks.get(parent)!=0xcc00)throw new AssertionError("Turning discarded an already displayed parent before replacement coverage");
        parent.wasPublished=false;previews.add(parent.key);b=build();
        if(!b.draws.contains(parent)||b.draws.size()!=4||b.fallbackMasks.get(parent)!=0xcc00)throw new AssertionError("Useful distant intermediate coverage did not fill only the missing quadrant");
        if(!fallbackRequests.contains(parent))throw new AssertionError("Needed intermediate mesh was not requested");
        parent.meshComplete=false;b=build();
        if(b.draws.contains(parent)||b.draws.size()!=3||!fallbackRequests.contains(parent))throw new AssertionError("Incomplete preview was shown or useful fallback preparation was skipped");
        parent.meshComplete=true;missing.meshComplete=true;b=build();
        if(b.draws.contains(parent)||fallbackRequests.contains(parent))throw new AssertionError("Already prepared children triggered unnecessary preview meshing");
        previews.clear();parent.wasPublished=true;missing.meshComplete=false;
        parent.retainedDetailStamp=0;parent.retainedDetailAllowed=false;b=build();
        if(b.draws.contains(parent)||b.draws.size()!=3)throw new AssertionError("Oversized retained satellite slab hid useful children after descent");
        parent.retainedDetailAllowed=true;b=build();
        if(!b.draws.contains(parent)||b.draws.size()!=4)throw new AssertionError("Useful retained geometry was rejected");
        missing.meshComplete=true;b=build();if(b.draws.contains(parent)||b.draws.size()!=4)throw new AssertionError("Ready children did not retire the retained parent");
        splits.clear();parent.meshComplete=false;
        for(int x=0;x<2;++x)for(int z=0;z<2;++z){
            LodTile child=store.get(1,-2+x,-2+z);child.meshComplete=false;
            for(int a=0;a<2;++a)for(int c=0;c<2;++c){LodTile fine=tile(0,child.tx*2+a,child.tz*2+c,true);fine.wasDrawn=true;}
        }
        b=build();if(b.draws.size()!=16||b.coverage!=128)throw new AssertionError("Coarsening lost cached grandchildren through unmeshed parents");
        parent.meshComplete=true;b=build();if(b.draws.size()!=1||b.draws.get(0)!=parent)throw new AssertionError("Completed coarse replacement did not retire cached descendants");
        LodView view=new LodView();set("view",view);set("store",store);set("horizon",new TerrainHorizon());
        set("camX",-.5);set("camZ",-.5);set("selectionFarQuality",128d);set("nearFour",1024d);
        var mv=java.nio.FloatBuffer.allocate(16);mv.put(0,1);mv.put(6,1);mv.put(9,-1);mv.put(15,1);
        var projection=java.nio.FloatBuffer.allocate(16);projection.put(0,1);projection.put(5,1);
        view.update(mv,projection,1920,1080);
        LodTile overview=tile(8,-1,-1,true);overview.wasDrawn=true;
        Method classify=LodManager.class.getDeclaredMethod("shouldSplit",int.class,int.class,int.class,double.class);classify.setAccessible(true);
        set("camY",65536d);classify.invoke(manager,8,-1,-1,0d);
        if(!overview.retainedDetailAllowed)throw new AssertionError("Satellite-sized cells were rejected");
        if(!overview.loadingDetailAllowed)throw new AssertionError("Good distant intermediate terrain was rejected");
        set("camY",40000d);classify.invoke(manager,8,-1,-1,0d);
        if(!overview.loadingDetailAllowed)throw new AssertionError("Useful shaped eight-pixel intermediate coverage was rejected");
        set("camY",25000d);classify.invoke(manager,8,-1,-1,0d);
        if(!overview.retainedDetailAllowed||overview.loadingDetailAllowed)throw new AssertionError("Retained loading geometry lost its bounded turn margin or fresh coverage became too coarse");
        set("camY",1000d);classify.invoke(manager,8,-1,-1,0d);
        if(overview.retainedDetailAllowed)throw new AssertionError("Descent retained oversized satellite cells");
        if(overview.loadingDetailAllowed)throw new AssertionError("Oversized first-use satellite slab was admitted after descent");
        set("camY",65536d);projection.put(0,16);projection.put(5,16);view.update(mv,projection,1920,1080,16);
        classify.invoke(manager,8,-1,-1,0d);
        if(!overview.retainedDetailAllowed)throw new AssertionError("Optical zoom removed already displayed satellite terrain");
        if(overview.loadingDetailAllowed)throw new AssertionError("Zoom admitted oversized first-use coverage");
        set("camY",1000d);classify.invoke(manager,8,-1,-1,0d);
        if(overview.retainedDetailAllowed)throw new AssertionError("Physical descent under zoom retained an oversized patch");
        projection.put(0,1);projection.put(5,1);view.update(mv,projection,1920,1080);set("camY",175d);
        LodTile close=tile(1,-1,-1,true);classify.invoke(manager,1,-1,-1,0d);
        if(close.loadingDetailAllowed)throw new AssertionError("Nearby terrain gained a coarse loading preview");
        // Actual missing-tile witness from the thirty-degree loading capture:
        // a6.9-pixel cell becomes20.2 pixels at the edge, without moving/zooming.
        set("camX",240.5);set("camY",2000d);set("camZ",328.5);
        LodTile turn=tile(8,2,-7,true);turn.wasDrawn=true;
        set("view",LodProjectionConeCheck.camera(-128.659808,60,.396162));
        double turnDistance=LodMath.distToSquare(240.5,328.5,8192,-28672,4096);
        classify.invoke(manager,8,2,-7,turnDistance);
        if(!turn.loadingDetailAllowed)throw new AssertionError("Actual pre-turn useful loading terrain was rejected");
        set("view",LodProjectionConeCheck.camera(-98.659808,60,.396162));classify.invoke(manager,8,2,-7,turnDistance);
        if(!turn.retainedDetailAllowed||turn.loadingDetailAllowed)throw new AssertionError("Actual thirty-degree turn unloaded retained terrain or admitted overly coarse fresh terrain");
        LodTile returned=tile(5,1,-4,true);returned.wasDrawn=true;
        double returnDistance=LodMath.distToSquare(240.5,328.5,512,-2048,512);
        set("view",LodProjectionConeCheck.camera(51.340192,60,.396162));classify.invoke(manager,5,1,-4,returnDistance);
        if(!returned.retainedDetailAllowed)throw new AssertionError("Opposite view removed an intact cached mesh before a turn back");
        double stable=LodProjectionConeCheck.camera(-128.659808,60,.396162).retainedCellPixels(5,Math.hypot(returnDistance,1744));
        for(int angle=0;angle<360;angle+=5)if(Math.abs(LodProjectionConeCheck.camera(angle,angle%80,.396162).retainedCellPixels(5,Math.hypot(returnDistance,1744))-stable)>1e-10)
            throw new AssertionError("Retained slab guard depends on camera orientation");
        checkApproachFallback(classify,published);
        set("camX",-.5);set("camY",175d);set("camZ",-.5);
        java.util.List<LodTile> fine=java.util.List.of(parent,missing,overview),coarse=java.util.List.of(close,parent);
        set("workLeaves",fine);set("loadingPreviewWork",coarse);
        Method meshAt=LodManager.class.getDeclaredMethod("meshWorkTile",int.class);meshAt.setAccessible(true);
        LodTile[] order={parent,close,missing,parent,overview};
        for(int i=0;i<order.length;++i)if(meshAt.invoke(manager,i)!=order[i])throw new AssertionError("Intermediate meshing starved nearby final detail");
        LodTile distant=tile(1,100,100,true);previews.add(distant.key);
        Method priority=LodManager.class.getDeclaredMethod("meshWorkPriority",LodTile.class);priority.setAccessible(true);
        long surfacePriority=(long)priority.invoke(manager,distant);
        if(surfacePriority!=1024||(long)priority.invoke(manager,close)>=surfacePriority)throw new AssertionError("Distant previews overtook physically nearby final detail");
        set("camY",2000d);
        if((long)priority.invoke(manager,distant)!=0)throw new AssertionError("Overview coverage remained behind distant final detail");
        Method configure=LodManager.class.getDeclaredMethod("configureSelection");configure.setAccessible(true);
        makamys.neodymium.config.Config.lodQuality=512;makamys.neodymium.config.Config.lodDistance=16384;
        set("loadingCoverage",true);configure.invoke(manager);
        Field far=LodManager.class.getDeclaredField("selectionFarQuality");far.setAccessible(true);
        if(Math.abs(far.getDouble(manager)-LodView.REFERENCE_FOCAL/8)>1e-9)throw new AssertionError("Initial coverage still demanded final distant detail");
        set("loadingCoverage",false);configure.invoke(manager);
        if(far.getDouble(manager)<=LodView.REFERENCE_FOCAL/4)throw new AssertionError("Final configured detail did not resume after coverage");
        makamys.neodymium.config.Config.lodQuality=64;set("loadingCoverage",true);configure.invoke(manager);
        if(far.getDouble(manager)!=64)throw new AssertionError("Coverage pass overrode a lower user quality setting");
        checkRadialCoverage(classify, mv, projection);
        checkRadialBackground(classify);
        checkZoomTiers(mv, projection);
        checkDrawPublication(parent);
        checkOffscreenParentHandoff();
        System.out.println("PASS: bounded distant intermediate quadrants, no unnecessary fallback meshes, nearby/oversized rejection, retained grandchildren, fair final/coverage mesh admission");
    }

    private static void checkOffscreenParentHandoff()throws Exception {
        // The cliff flight published this 8,192-block tile, briefly replaced
        // it with its parent, then returned to finer demand offscreen.
        LodTile offscreen=tile(9,-1,3,true), coarser=tile(10,-1,1,true);
        splits.add(offscreen.key);
        set("drawTiles",new java.util.ArrayList<LodTile>());
        Method publish=LodManager.class.getDeclaredMethod("publishDrawSelection",java.util.List.class,
                LodLongSet.class,java.util.IdentityHashMap.class);
        publish.setAccessible(true);
        if ((boolean)ready.invoke(manager,offscreen)) throw new AssertionError("Unpublished coarse mesh was admitted");
        LodLongSet keys=new LodLongSet();keys.add(offscreen.key);
        publish.invoke(manager,java.util.List.of(offscreen),keys,new java.util.IdentityHashMap<>());
        keys=new LodLongSet();keys.add(coarser.key);
        publish.invoke(manager,java.util.List.of(coarser),keys,new java.util.IdentityHashMap<>());
        if (offscreen.wasDrawn || keys.contains(offscreen.key) || !(boolean)ready.invoke(manager,offscreen))
            throw new AssertionError("The offscreen fallback did not survive temporary coarsening");
        offscreen.meshComplete=false;
        if ((boolean)ready.invoke(manager,offscreen)) throw new AssertionError("Publication history admitted an incomplete mesh");
        splits.remove(offscreen.key);
    }

    private static void checkRadialCoverage(Method classify, java.nio.FloatBuffer matrix,
            java.nio.FloatBuffer projection) throws Exception {
        set("canGenerate",true);
        set("loadingCoverage",true);
        set("camX",0d);
        set("camY",175d);
        set("camZ",0d);
        makamys.neodymium.config.Config.lodGenerate=true;
        LodView view=new LodView();
        set("view",view);
        boolean checkedSplit=false,checkedLeaf=false;
        for(int level=4;level<=10;++level){
            int tileX=Math.max(1,8192/LodMath.tileSizeBlocks(level));
            double distance=(double)tileX*LodMath.tileSizeBlocks(level);
            projection.put(0,1);projection.put(5,1);
            view.update(matrix,projection,1920,1080,1);
            boolean normal=(boolean)classify.invoke(manager,level,tileX,0,distance);
            boolean opposite=(boolean)classify.invoke(manager,level,-tileX-1,0,distance);
            projection.put(0,256);projection.put(5,256);
            view.update(matrix,projection,1920,1080,256);
            boolean zoomed=(boolean)classify.invoke(manager,level,tileX,0,distance);
            if(normal!=opposite||normal!=zoomed)
                throw new AssertionError("Cold seed coverage followed the camera or changed with zoom");
            checkedSplit|=normal;
            checkedLeaf|=!normal;
        }
        if(!checkedSplit||!checkedLeaf)throw new AssertionError("Coverage did not select multiple detail levels");
    }

    private static void checkApproachFallback(Method classify,LodLongSet published)throws Exception {
        // Flight frame 12 approached a previously partial parent from 632 to 575 blocks.
        LodTile parent=tile(5,-3,1,true);
        set("view",LodProjectionConeCheck.camera(-128.659808,4,.396162));
        set("camY",68.62d);set("camZ",328.5d);set("camX",-479.40489585117587d);
        double range=LodMath.distToSquare(-479.40489585117587,328.5,-1536,512,512);
        classify.invoke(manager,5,-3,1,range);
        if (parent.retainedDetailAllowed || parent.loadingDetailAllowed)
            throw new AssertionError("An unpublished approach parent gained coarse coverage");
        published.add(parent.key);
        classify.invoke(manager,5,-3,1,range);
        if (parent.retainedDetailAllowed) throw new AssertionError("An entire coarse tile gained the partial margin");
        parent.drawCoverageMask=0xcc00;
        classify.invoke(manager,5,-3,1,range);
        if (!parent.retainedDetailAllowed || parent.loadingDetailAllowed)
            throw new AssertionError("A published partial parent opened the reproduced travel hole");
        set("camX",-550d);
        range=LodMath.distToSquare(-550,328.5,-1536,512,512);
        classify.invoke(manager,5,-3,1,range);
        if (parent.retainedDetailAllowed) throw new AssertionError("An oversized partial parent stayed eligible");
        published.remove(parent.key);
    }

    private static void checkRadialBackground(Method classify) throws Exception {
        double y = 131072;
        set("camY", y);
        set("selectionFarQuality", 512d);
        set("loadingCoverage", false);
        LodView away = LodProjectionConeCheck.camera(0, 12, .396162);
        set("view", away);
        int level = 9, tz = -16;
        int span = LodMath.tileSizeBlocks(level);
        double distance = -(tz + 1d) * span;
        double range = Math.hypot(distance, y - 256);
        if (away.visible(0, tz * (double) span, span, y) || away.retainedCellPixels(level, range) > 8
                || away.turnCellPixels(level, Math.hypot(distance, y - 320)) <= 8)
            throw new AssertionError("Offscreen witness does not distinguish the radial target from the worst-case cone");
        LodTile covered = tile(level, 0, tz, true);
        splits.remove(covered.key);
        if ((boolean) classify.invoke(manager, level, 0, tz, distance))
            throw new AssertionError("A seeded background tile still refined for the hypothetical turn");

        int coarse = 13, farZ = -2;
        int coarseSpan = LodMath.tileSizeBlocks(coarse);
        double coarseDistance = -(farZ + 1d) * coarseSpan;
        if (away.visible(0, farZ * (double) coarseSpan, coarseSpan, y)
                || !(boolean) classify.invoke(manager, coarse, 0, farZ, coarseDistance))
            throw new AssertionError("The background lost its unzoomed coverage floor");

        // The old wide lens put this cell below the 1.75 px split floor.
        // Keep the same tile and turn, with enough focal length to resolve it.
        LodView toward = LodProjectionConeCheck.camera(180, 45, 1.0);
        set("view", toward);
        if (!toward.visible(0, tz * (double) span, span, y)
                || !(boolean) classify.invoke(manager, level, 0, tz, distance))
            throw new AssertionError("Turning toward the same tile did not restore visible detail");

        set("camY", 175d);
        set("nearOne", 512d);
        set("view", LodProjectionConeCheck.camera(0, 0, .2));
        int nearLevel = 1, nearZ = -9;
        LodTile near = tile(nearLevel, 0, nearZ, true);
        splits.remove(near.key);
        if ((boolean) classify.invoke(manager, nearLevel, 0, nearZ, 256d))
            throw new AssertionError("Offscreen near terrain requested full block detail");
        if (!(boolean) classify.invoke(manager, nearLevel, 0, -3, 64d))
            throw new AssertionError("Offscreen coverage lost the close native handoff band");
        set("view", LodProjectionConeCheck.camera(180, 0, .2));
        if (!(boolean) classify.invoke(manager, nearLevel, 0, nearZ, 256d))
            throw new AssertionError("Visible near terrain lost full block detail");
    }

    private static void checkDrawPublication(LodTile tile)throws Exception{
        set("drawTiles",java.util.List.of(tile));
        LodLongSet keys=new LodLongSet();keys.add(tile.key);
        set("drawTileKeys",keys);set("maskRevision",73L);
        Method publish=LodManager.class.getDeclaredMethod("publishDrawSelection",java.util.List.class,LodLongSet.class,java.util.IdentityHashMap.class);
        publish.setAccessible(true);
        var masks=new java.util.IdentityHashMap<LodTile,Integer>();
        publish.invoke(manager,java.util.List.of(tile),keys,masks);
        Field revision=LodManager.class.getDeclaredField("drawTilesRevision");revision.setAccessible(true);
        Field nativeMask=LodManager.class.getDeclaredField("maskRevision");nativeMask.setAccessible(true);
        if(revision.getLong(manager)!=0||nativeMask.getLong(manager)!=73)
            throw new AssertionError("Identical draws churned visibility or native ownership");
        masks.put(tile,4);
        publish.invoke(manager,java.util.List.of(tile),keys,masks);
        if(revision.getLong(manager)!=1||nativeMask.getLong(manager)!=Long.MIN_VALUE||tile.drawCoverageMask!=4)
            throw new AssertionError("Changed fallback mask did not invalidate the published draw");
    }

    private static void checkZoomTiers(java.nio.FloatBuffer matrix,
            java.nio.FloatBuffer projection) throws Exception {
        set("loadingCoverage",false);
        set("camX",-.5d);
        set("camY",32768d);
        set("camZ",-.5d);
        set("selectionFarQuality",128d);
        LodView view=new LodView();
        projection.put(0,16);
        projection.put(5,16);
        view.update(matrix,projection,1920,1080,16);
        set("view",view);
        if(new LodView(view).magnification()!=16)throw new AssertionError("Selection snapshot lost the lens magnification");
        Method classify=LodManager.class.getDeclaredMethod("shouldSplit",int.class,int.class,int.class,
                double.class,boolean.class,double.class);
        classify.setAccessible(true);
        boolean checkedIntermediate=false;
        for(int level=1;level<=9;++level){
            LodTile tile=tile(level,-1,-1,true);
            splits.remove(tile.key);
            boolean intermediate=(boolean)classify.invoke(manager,level,-1,-1,0d,false,8d);
            splits.remove(tile.key);
            boolean finalDetail=(boolean)classify.invoke(manager,level,-1,-1,0d,false,1d);
            if(intermediate&&!finalDetail)throw new AssertionError("An intermediate zoom tier demanded more than final detail");
            checkedIntermediate|=!intermediate&&finalDetail;
        }
        if(!checkedIntermediate)throw new AssertionError("The first zoom tier jumped straight to final detail");

        set("lastSelectX",-.5d);
        set("lastSelectY",32768d);
        set("lastSelectZ",-.5d);
        int unbuilt = 9, tx = 0, tz = 0;
        double distance = Math.sqrt(.5);
        long key = LodMath.tileKey(unbuilt, tx, tz);
        set("coverage", (float) LodSettings.radius() - 1);
        if ((boolean) classify.invoke(manager, unbuilt, tx, tz, distance, false, 8d) || !blocked.contains(key))
            throw new AssertionError("An incomplete footprint skipped the parent refinement frontier");
        set("coverage", (float) LodSettings.radius());
        if (!(boolean) classify.invoke(manager, unbuilt, tx, tz, distance, false, 8d) || blocked.contains(key))
            throw new AssertionError("A retained radial footprint still required a redundant parent");
        splits.remove(key);
        set("lastSelectX",0d);
        if ((boolean) classify.invoke(manager, unbuilt, tx, tz, distance, false, 8d) || !blocked.contains(key))
            throw new AssertionError("A changed position reused the previous footprint as proof");
    }
}

package makamys.neodymium.lod;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import makamys.neodymium.config.Config;

/** Final zoom requests should finish one visible tile before starting the next. */
public final class LodZoomTileRequestCheck {
    public static void main(String[] args) throws Exception {
        Class<?> unsafeType=Class.forName("sun.misc.Unsafe");
        Field unsafeField=unsafeType.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        LodManager manager=(LodManager)unsafeType.getMethod("allocateInstance",Class.class)
                .invoke(unsafeField.get(null),LodManager.class);
        checkDispatch(manager);
        LodStore store=new LodStore(region->region.state=LodStore.REGION_LOADED,false);
        LodTile first=store.getOrCreate(2,-2,1,0), second=store.getOrCreate(2,3,-4,0);
        LodTile offscreen=store.getOrCreate(2,5,6,0);
        first.workPriority=1;
        second.workPriority=2;
        offscreen.workPriority=Double.POSITIVE_INFINITY;
        LodLongMap<Long> requests=new LodLongMap<>();
        set(manager,"store",store);
        set(manager,"workLeaves",List.of(first,second,offscreen));
        set(manager,"zoomBranchWork",List.of());
        set(manager,"zoomPromotionWork",List.of());
        set(manager,"requested",requests);
        set(manager,"clientSampleCache",new LodClientSampleCache(16));
        set(manager,"canGenerate",true);
        set(manager,"selectedZoomDetailLimit",16);
        Method fill=LodManager.class.getDeclaredMethod("requestVisibleZoomData",long.class,int[].class);
        fill.setAccessible(true);
        boolean generate=Config.lodGenerate;
        try {
            Config.lodGenerate=true;
            int[] budget={23,0};
            fill.invoke(manager,0L,budget);
            if(requests.size()!=0)throw new AssertionError("Unzoomed demand went through the zoom request pass");
            set(manager,"selectedZoomed",true);
            fill.invoke(manager,0L,budget);
            if(count(requests,first)!=16||count(requests,second)!=7||budget[0]!=0)
                throw new AssertionError("Final zoom scattered requests before finishing the first visible tile");
            budget[0]=23;
            fill.invoke(manager,0L,budget);
            if(count(requests,second)!=16||count(requests,offscreen)!=0||budget[0]!=14)
                throw new AssertionError("Zoom pass repeated in-flight requests or took offscreen slots");
            LodTile child=store.getOrCreate(2,-8,3,0);
            requests.clear();
            set(manager,"zoomPromotionWork",List.of(child));
            budget[0]=24;
            fill.invoke(manager,0L,budget);
            if(count(requests,child)!=1||count(requests,first)!=16||count(requests,second)!=7||budget[0]!=0)
                throw new AssertionError("Early groups must preserve most of the useful tier bandwidth");
            requests.clear();
            set(manager,"promoteFinalZoomGroups",true);
            budget[0]=24;
            fill.invoke(manager,0L,budget);
            if(count(requests,child)!=6||count(requests,first)!=16||count(requests,second)!=2||budget[0]!=0)
                throw new AssertionError("Refining children must leave the main tier three quarters of the refill budget");
        } finally {
            Config.lodGenerate=generate;
        }
        checkGroupPublication(unsafeType, unsafeField.get(null));
        System.out.println("PASS: ordered zoom requests, bounded child requests and whole-group publication");
    }

    private static void checkDispatch(LodManager manager){
        manager.updateZoomDispatch(1,1,0,175,0,true);
        manager.updateZoomDispatch(500_000_000L,1,0,175,0,true);
        if(manager.directZoomSamples())throw new AssertionError("Early dispatch");
        manager.updateZoomDispatch(500_000_001L,1,0,175,0,true);
        if(!manager.directZoomSamples())throw new AssertionError("Stationary zoom did not engage");
        manager.updateZoomDispatch(600_000_001L,1,1,175,0,true);
        if(manager.directZoomSamples())throw new AssertionError("Movement kept dispatch enabled");
        manager.updateZoomDispatch(1_200_000_001L,2,1,175,0,true);
        if(manager.directZoomSamples())throw new AssertionError("Turn kept dispatch enabled");
        manager.updateZoomDispatch(1_800_000_001L,2,1,175,0,true);
        manager.updateZoomDispatch(1_800_000_002L,2,1,175,0,false);
        if(manager.directZoomSamples())throw new AssertionError("Release kept dispatch enabled");
    }

    private static void checkGroupPublication(Class<?> unsafeType, Object unsafe) throws Exception {
        Class<?> buildType = Class.forName("makamys.neodymium.lod.LodManager$SelectionBuild");
        Object build = unsafeType.getMethod("allocateInstance", Class.class).invoke(unsafe, buildType);
        long stamp = 37, parent = LodMath.tileKey(5, -1, 2);
        LodLongMap<LodTile[]> groups = new LodLongMap<>();
        LodLongSet drawn = new LodLongSet();
        LodTile[] children = new LodTile[4];
        for (int i = 0; i < children.length; ++i) {
            LodTile tile = children[i] = new LodTile(4, -2 + (i & 1), 4 + (i >> 1));
            tile.nativeCoverageStamp = stamp;
            if (i == 3) continue;
            tile.exact = LodMath.CELL_COUNT;
            tile.gpuFirstVertex = 0;
            tile.meshedVersion = 0;
            tile.meshGood = tile.meshComplete = true;
        }
        groups.put(parent, children);
        set(build, "zoomGroups", groups);
        set(build, "drawnZoomGroups", drawn);
        set(build, "coverageStamp", stamp);
        Method draw = buildType.getDeclaredMethod("drawZoomGroup", long.class);
        draw.setAccessible(true);
        if ((boolean) draw.invoke(build, parent) || !drawn.isEmpty() || children[0].drawBuildMeshStamp == stamp) {
            throw new AssertionError("A ready child must wait for its unfinished sibling");
        }
        children[3].nativeCoverageValue = true;
        if (!(boolean) draw.invoke(build, parent) || !drawn.contains(parent)) {
            throw new AssertionError("Ready native coverage can complete a sibling group");
        }
        for (LodTile tile : children) if (tile.drawBuildMeshStamp != stamp) {
            throw new AssertionError("Published siblings must stay resident through a yielded selection");
        }
    }

    private static void set(Object target,String name,Object value) throws Exception {
        Field field=target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target,value);
    }

    private static int count(LodLongMap<Long> requests,LodTile tile) {
        int edge=1<<tile.level, count=0;
        for(int z=0;z<edge;++z)for(int x=0;x<edge;++x)
            if(requests.containsKey(LodMath.chunkKey(tile.tx*edge+x,tile.tz*edge+z)))++count;
        return count;
    }
}

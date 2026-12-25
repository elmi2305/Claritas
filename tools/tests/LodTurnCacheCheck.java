package makamys.neodymium.lod;

import java.lang.reflect.*;

/** Execute real eviction: changing view must not retire in-range geometry while headroom remains. */
public final class LodTurnCacheCheck {
    static Object unsafe;static Method allocate;static LodManager manager;
    static void set(Object o,String name,Object value)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);f.set(o,value);}
    static void require(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        manager=(LodManager)allocate.invoke(unsafe,LodManager.class);LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        set(manager,"store",store);set(manager,"retainedCacheTileLimit",1024);LodLongSet active=new LodLongSet();set(manager,"activeRegions",active);
        makamys.neodymium.config.Config.lodDistance=64;
        LodTile cached=store.getOrCreate(0,0,0,0),outside=store.getOrCreate(0,1024,0,0),selected=store.getOrCreate(0,-1024,0,0);
        cached.wasDrawn=true;active.add(LodMath.regionKeyOf(selected.level,selected.tx,selected.tz));
        Method evict=LodManager.class.getDeclaredMethod("evict",long.class);evict.setAccessible(true);evict.invoke(manager,60000L);
        require(store.tiles.get(cached.key)==cached,"Looking away evicted old in-range geometry despite free cache");
        require(store.tiles.get(outside.key)==null,"Travel retained out-of-range cache indefinitely");
        require(store.tiles.get(selected.key)==selected,"Active selection was evicted");
        LodGpu gpu=(LodGpu)allocate.invoke(unsafe,LodGpu.class);set(gpu,"trackedVertexBytes",(4L<<20)*LodMesher.VERTEX_BYTES);set(gpu,"used",0);
        set(manager,"gpu",gpu);set(manager,"gpuReady",true);
        Method pressure=LodManager.class.getDeclaredMethod("retainedCachePressure");pressure.setAccessible(true);
        long reservation=makamys.neodymium.renderer.GpuMemoryLedger.availableBytes()-1;
        require(makamys.neodymium.renderer.GpuMemoryLedger.reserve(makamys.neodymium.renderer.GpuMemoryLedger.Kind.LOD_VERTEX,reservation),"GPU accounting fixture");
        try{
            require(!(boolean)pressure.invoke(manager),"Reserved GPU capacity with reusable free ranges purged cache unnecessarily");
            set(gpu,"used",(4<<20)-1);
            require((boolean)pressure.invoke(manager),"A full arena and exhausted GPU budget did not reclaim unused cache");
        }finally{makamys.neodymium.renderer.GpuMemoryLedger.change(makamys.neodymium.renderer.GpuMemoryLedger.Kind.LOD_VERTEX,-reservation);set(manager,"gpuReady",false);}
        set(manager,"retainedCacheTileLimit",1);evict.invoke(manager,60001L);
        require(store.tiles.get(cached.key)==null&&store.tiles.get(selected.key)==selected,"CPU cache pressure did not reclaim only unused regions");
        // A yielded next-selection context owns its regions before publication.
        LodTile pending=store.getOrCreate(0,2048,0,0);Class<?> build=Class.forName("makamys.neodymium.lod.LodManager$SelectionBuild");
        Object snapshot=allocate.invoke(unsafe,build);LodLongSet regions=new LodLongSet();regions.add(LodMath.regionKeyOf(0,pending.tx,pending.tz));
        set(snapshot,"regions",regions);set(manager,"selectionBuild",snapshot);evict.invoke(manager,60002L);
        require(store.tiles.get(pending.key)==pending,"Unpublished next-selection region was evicted");

        set(manager,"horizon",new TerrainHorizon());set(manager,"camY",131072d);
        set(manager,"selectionFarQuality",192d);set(manager,"splitTiles",new LodLongSet());set(manager,"blockedRefinement",new LodLongSet());
        LodView overview=LodProjectionConeCheck.camera(0,75,1.5);
        set(manager,"view",overview);
        Method shouldSplit=LodManager.class.getDeclaredMethod("shouldSplit",int.class,int.class,int.class,double.class,boolean.class);
        shouldSplit.setAccessible(true);
        require(!overview.visible(0,-65536,16384,131072),"Turn test does not exercise off-screen terrain");
        LodTile parent=store.getOrCreate(10,0,-4,1);parent.known=parent.exact=LodMath.CELL_COUNT;
        require((boolean)shouldSplit.invoke(manager,10,0,-4,49152d,false),"Offscreen tile lost satellite detail");
        require(!(boolean)shouldSplit.invoke(manager,8,0,-16,61440d,false),"Turn preparation split already useful cells");
        set(manager,"view",LodProjectionConeCheck.camera(0,75,16));
        require((boolean)shouldSplit.invoke(manager,10,0,-4,49152d,false),"Narrowing the lens coarsened the background");
        System.out.println("PASS: in-range draw cache survives camera changes; travel/CPU/GPU pressure reclaim unused cache; free GPU ranges and active/pending selections remain protected");
    }
}

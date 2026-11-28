package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.util.*;

/** Exercise real sample admission and CPU eviction without a world or GL context. */
public class LodClientSampleRecoveryCheck {
    static void set(Object target,Class<?> type,String name,Object value)throws Exception{
        Field f=type.getDeclaredField(name);f.setAccessible(true);f.set(target,value);
    }
    static void managerField(LodManager m,String name,Object value)throws Exception{set(m,LodManager.class,name,value);}
    static LodSample sample(int source,int height){
        LodSample s=new LodSample(-1,2,source);Arrays.fill(s.height,(short)height);
        Arrays.fill(s.groundHeight,(short)height);Arrays.fill(s.block,(short)1);
        Arrays.fill(s.sideBlock,(short)1);Arrays.fill(s.groundBlock,(short)1);
        // The resolved water path does not initialize Minecraft's block registry.
        Arrays.fill(s.depth,(byte)1);Arrays.fill(s.floorBlock,(short)1);return s;
    }
    static void exact(LodStore store,int height){
        LodTile fine=store.get(0,-1,2);
        if(fine==null||fine.known!=256)throw new AssertionError("Authoritative fine data not restored after CPU eviction");
        for(short h:fine.height)if(h!=height)throw new AssertionError("Older asynchronous data replaced the client snapshot");
    }
    public static void main(String[] args)throws Exception{
        Class<?> unsafeType=Class.forName("sun.misc.Unsafe");Field f=unsafeType.getDeclaredField("theUnsafe");f.setAccessible(true);
        Object unsafe=f.get(null);Method allocate=unsafeType.getMethod("allocateInstance",Class.class);
        LodManager manager=(LodManager)allocate.invoke(unsafe,LodManager.class);
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);store.maxLevel=8;
        LodLongSet owners=new LodLongSet(),generation=new LodLongSet();generation.add(LodMath.tileKey(0,-1,2));
        LodClientSampleCache cache=new LodClientSampleCache(4096);
        managerField(manager,"store",store);managerField(manager,"clientSamples",owners);
        try{managerField(manager,"clientSampleCache",cache);}catch(NoSuchFieldException baseline){}
        managerField(manager,"generationLeaves",generation);managerField(manager,"clientSurfaceBottom",new LodLongMap<short[]>());
        managerField(manager,"dirtyClientChunks",new LinkedHashSet<Long>());managerField(manager,"horizonProofs",new LodLongMap<>());
        LodLongMap<Long> requested=new LodLongMap<>();managerField(manager,"requested",requested);
        for(String n:new String[]{"sampleColors","sampleAux","sampleGroundColors"})managerField(manager,n,new int[256]);
        for(String n:new String[]{"sampleTop","sampleSide","sampleGround"})managerField(manager,n,new short[256]);
        Class<?> colors=Class.forName("makamys.neodymium.lod.LodColors$Table");Constructor<?> ctor=colors.getDeclaredConstructor();ctor.setAccessible(true);
        Object table=ctor.newInstance();for(String n:new String[]{"topBase","sideBase"})set(table,colors,n,new int[64]);
        for(String n:new String[]{"topTint","sideTint"})set(table,colors,n,new byte[64]);
        set(table,colors,"water",new boolean[64]);
        Field tableField=LodColors.class.getDeclaredField("table");tableField.setAccessible(true);Object previousTable=tableField.get(null);tableField.set(null,table);
        Field instance=LodManager.class.getDeclaredField("instance");instance.setAccessible(true);Object previous=instance.get(null);instance.set(null,manager);
        try{
            Method apply=LodManager.class.getDeclaredMethod("applySample",LodSample.class);apply.setAccessible(true);
            Method request=LodManager.class.getDeclaredMethod("request",int.class,int.class,long.class,int[].class,boolean.class);request.setAccessible(true);
            LodSample current=sample(LodSample.SOURCE_CLIENT,64);apply.invoke(manager,current);exact(store,64);
            store.removeRegion(store.regions.get(LodMath.regionKeyOf(0,-1,2)),t->{});
            if(!owners.contains(LodMath.chunkKey(-1,2)))throw new AssertionError("Fixture did not retain historical ownership");
            apply.invoke(manager,sample(LodSample.SOURCE_DISK,32));exact(store,64);
            // The replay also restores the authoritative coarse pyramid.
            LodTile parent=store.get(1,-1,1);if(parent.height[15]!=64)throw new AssertionError("Coarse authority changed");
            store.removeRegion(store.regions.get(LodMath.regionKeyOf(0,-1,2)),t->{});
            long key=LodMath.chunkKey(-1,2);requested.put(key,1L);int[] budget={256,1};
            request.invoke(manager,-1,2,0L,budget,false);exact(store,64);
            if(budget[0]!=256||budget[1]!=0)throw new AssertionError("Replay bypassed capture quota or consumed I/O");
            store.removeRegion(store.regions.get(LodMath.regionKeyOf(0,-1,2)),t->{});
            request.invoke(manager,-1,2,0L,budget,false);
            if(store.get(0,-1,2)!=null)throw new AssertionError("Exhausted quota did not defer replay");
            LodManager.markClientChunkDirty(-1,2);apply.invoke(manager,sample(LodSample.SOURCE_DISK,30));
            if(cache.get(key)!=null||store.get(0,-1,2)!=null)throw new AssertionError("Dirty packet allowed stale snapshot restoration");
            apply.invoke(manager,sample(LodSample.SOURCE_CLIENT,65));exact(store,65);
            LodClientSampleCache bounded=new LodClientSampleCache(3);bounded.put(1,current);bounded.put(2,current);bounded.put(3,current);
            bounded.get(1);bounded.put(4,current);
            if(bounded.size()!=3||bounded.get(2)!=null||bounded.get(1)!=current)throw new AssertionError("Snapshot cache is not bounded LRU");
            LodLongSet keep=new LodLongSet();keep.add(4);bounded.retainKeys(keep);
            if(bounded.size()!=1||bounded.get(4)!=current)throw new AssertionError("Spatial pruning retained snapshots");
            System.out.println("PASS: CPU eviction replays newer client terrain and coarse data; queued disk reads cannot block replay; quota, dirty invalidation and bounded retention hold");
        }finally{instance.set(null,previous);tableField.set(null,previousTable);}
    }
}

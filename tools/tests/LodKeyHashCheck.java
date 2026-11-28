package makamys.neodymium.lod;

import gnu.trove.iterator.TLongIterator;
import java.util.*;

/** Independent raw-key oracles, including aligned coordinates and inverse iteration. */
public class LodKeyHashCheck {
    public static void main(String[] args)throws Exception{
        Random random=new Random(0x6861736867726964L);
        for(int i=0;i<1_000_000;++i){long key=random.nextLong();if(LodKeyHash.unmix(LodKeyHash.mix(key))!=key)throw new AssertionError("Key inverse");}
        LodLongSet set=new LodLongSet(),copy=new LodLongSet();LodLongMap<Long> map=new LodLongMap<>();
        Set<Long> expected=new HashSet<>();Map<Long,Long> expectedMap=new HashMap<>();
        List<Long> keys=new ArrayList<>(List.of(0L,Long.MIN_VALUE,Long.MAX_VALUE,-1L));
        for(int level=0;level<=14;++level)for(int x=-16;x<=16;++x)for(int z=-16;z<=16;++z)keys.add(LodMath.tileKey(level,x,z));
        for(int i=0;i<20000;++i)keys.add(LodMath.chunkKey((random.nextInt(20000)-10000)*512,(random.nextInt(20000)-10000)*512));
        for(long key:keys){
            if(set.add(key)!=expected.add(key))throw new AssertionError("Set insertion");
            long value=key^0x7175657279L;
            if(!Objects.equals(map.put(key,value),expectedMap.put(key,value)))throw new AssertionError("Map replacement");
            copy.add(key);
        }
        if(!set.equals(copy)||set.hashCode()!=copy.hashCode())throw new AssertionError("Set equality");
        Set<Long> observed=new HashSet<>();
        for(TLongIterator it=set.iterator();it.hasNext();){long key=it.next();observed.add(key);if((key&3)==0){it.remove();expected.remove(key);}}
        if(!observed.equals(copyKeys(copy)))throw new AssertionError("Raw iteration");
        if(!copyKeys(set).equals(expected))throw new AssertionError("Iterator removal");
        for(int i=0;i<keys.size();++i){long key=keys.get(i);
            if(set.contains(key)!=expected.contains(key)||!Objects.equals(map.get(key),expectedMap.get(key)))throw new AssertionError("Lookup");
            if(i%3==0&&!Objects.equals(map.remove(key),expectedMap.remove(key)))throw new AssertionError("Map removal");
        }
        if(map.size()!=expectedMap.size()||!new HashSet<>(map.valueCollection()).equals(new HashSet<>(expectedMap.values())))throw new AssertionError("Value view");
        set.removeIf(key->(key&7)==3);expected.removeIf(key->(key&7)==3);
        if(!copyKeys(set).equals(expected))throw new AssertionError("Predicate removal");
        map.retainKeys(set);expectedMap.keySet().retainAll(expected);
        for(long key:keys)if(!Objects.equals(map.get(key),expectedMap.get(key)))throw new AssertionError("Native owner/key retention");
        LodLongSet added=new LodLongSet();added.addAll(set);added.addAll(copy);
        Set<Long> expectedAdded=new HashSet<>(expected);expectedAdded.addAll(copyKeys(copy));
        if(!copyKeys(added).equals(expectedAdded))throw new AssertionError("Set union");
        added.removeAll(set);expectedAdded.removeAll(expected);
        if(!copyKeys(added).equals(expectedAdded))throw new AssertionError("Set difference");
        LodLongSet reusable=new LodLongSet(4096),held=new LodLongSet();
        for(int i=8;i<2048;i++)held.add(LodMath.chunkKey(i,-i));
        Object buckets=backing(reusable,"_set"),states=backing(reusable,"_states");
        for(int cycle=0;cycle<100;cycle++){
            reusable.clear();for(int i=0;i<2048;i++)reusable.add(LodMath.chunkKey(i,-i));
            reusable.removeAll(held);
            if(reusable.size()!=8)throw new AssertionError("Repeated bulk difference membership");
            for(int i=0;i<8;i++)if(!reusable.contains(LodMath.chunkKey(i,-i)))throw new AssertionError("Retained column lost");
            if(backing(reusable,"_set")!=buckets||backing(reusable,"_states")!=states)throw new AssertionError("Bulk difference replaced reusable storage");
        }
        reusable.removeAll(reusable);if(!reusable.isEmpty())throw new AssertionError("Self difference");
        map.retainKeys(new LodLongSet());if(map.size()!=0)throw new AssertionError("Empty native owners");
        Set<Integer> originalHashes=new HashSet<>(),mixedHashes=new HashSet<>();int grid=0;
        for(int x=-64;x<=64;++x)for(int z=-64;z<=64;++z){long key=LodMath.tileKey(7,x,z),mixed=LodKeyHash.mix(key);originalHashes.add((int)(key^(key>>>32)));mixedHashes.add((int)(mixed^(mixed>>>32)));++grid;}
        if(mixedHashes.size()<grid*.99)throw new AssertionError("Poor grid distribution");
        set.clear();map.clear();if(!set.isEmpty()||map.size()!=0)throw new AssertionError("Clear");
        System.out.println("PASS: 1000000 inverse checks; "+keys.size()+" raw-key set/map operations; 100 bulk differences retain backing arrays and self difference clears; grid hash diversity "+originalHashes.size()+" -> "+mixedHashes.size()+" / "+grid);
    }
    static Set<Long> copyKeys(LodLongSet source){Set<Long> result=new HashSet<>();for(TLongIterator it=source.iterator();it.hasNext();)result.add(it.next());return result;}
    static Object backing(LodLongSet set,String name)throws Exception{
        java.lang.reflect.Field entries=LodLongSet.class.getDeclaredField("entries");entries.setAccessible(true);Object storage=entries.get(set);
        for(Class<?> type=storage.getClass();type!=null;type=type.getSuperclass())try{
            java.lang.reflect.Field f=type.getDeclaredField(name);f.setAccessible(true);return f.get(storage);
        }catch(NoSuchFieldException ignored){}
        throw new AssertionError("Missing backing array "+name);
    }
}

package makamys.neodymium.lod;

import java.util.LinkedHashMap;

/** Bounded, client-thread-owned snapshots. Client samples never enter the worker pool. */
final class LodClientSampleCache {
    private final int limit;
    private final LinkedHashMap<Long,LodSample> samples=new LinkedHashMap<>(16,.75f,true);
    LodClientSampleCache(int limit){if(limit<=0)throw new IllegalArgumentException("limit");this.limit=limit;}
    void put(long key,LodSample sample){
        if(sample.source!=LodSample.SOURCE_CLIENT)throw new IllegalArgumentException("Only client snapshots may be retained");
        samples.put(key,sample);
        if(samples.size()>limit){var oldest=samples.entrySet().iterator();oldest.next();oldest.remove();}
    }
    LodSample get(long key){return samples.get(key);}
    boolean contains(long key){return samples.containsKey(key);}
    void remove(long key){samples.remove(key);}
    void retainKeys(LodLongSet keys){samples.keySet().removeIf(key->!keys.contains(key));}
    int size(){return samples.size();}
}

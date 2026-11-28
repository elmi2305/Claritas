package makamys.neodymium.lod;

import gnu.trove.map.hash.TLongObjectHashMap;
import java.util.Collection;
import gnu.trove.iterator.TLongObjectIterator;

/** Primitive coordinate lookup with well-distributed internal hashes; values keep raw keys. */
public final class LodLongMap<V> {
    private final TLongObjectHashMap<V> entries=new TLongObjectHashMap<>();
    public V get(long key){return entries.get(LodKeyHash.mix(key));}
    public V put(long key,V value){return entries.put(LodKeyHash.mix(key),value);}
    public V remove(long key){return entries.remove(LodKeyHash.mix(key));}
    public boolean containsKey(long key){return entries.containsKey(LodKeyHash.mix(key));}
    public int size(){return entries.size();}
    public void clear(){entries.clear();}
    public Collection<V> valueCollection(){return entries.valueCollection();}
    public void retainKeys(LodLongSet keys){
        TLongObjectIterator<V> iterator=entries.iterator();
        while(iterator.hasNext()){iterator.advance();if(!keys.contains(LodKeyHash.unmix(iterator.key())))iterator.remove();}
    }
}

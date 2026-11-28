package makamys.neodymium.lod;

import gnu.trove.iterator.TLongIterator;
import gnu.trove.set.hash.TLongHashSet;
import java.util.function.LongPredicate;

/** Raw-key API and iteration with bijectively scrambled internal coordinate keys. */
public final class LodLongSet {
    private final TLongHashSet entries;
    public LodLongSet(){entries=new TLongHashSet();}
    public LodLongSet(int capacity){entries=new TLongHashSet(capacity);}
    LodLongSet(LodLongSet source){entries=new TLongHashSet(source.entries);}
    public boolean add(long key){return entries.add(LodKeyHash.mix(key));}
    public boolean contains(long key){return entries.contains(LodKeyHash.mix(key));}
    public boolean remove(long key){return entries.remove(LodKeyHash.mix(key));}
    public void addAll(LodLongSet other){entries.addAll(other.entries);}
    /** Bulk difference without temporary arrays or shrinking storage that the next frame reuses. */
    public void removeAll(LodLongSet other){
        if(other==this){clear();return;}
        entries.tempDisableAutoCompaction();
        try{TLongIterator iterator=other.entries.iterator();while(iterator.hasNext())entries.remove(iterator.next());}
        finally{entries.reenableAutoCompaction(false);}
    }
    public void removeIf(LongPredicate predicate){
        TLongIterator iterator=iterator();while(iterator.hasNext())if(predicate.test(iterator.next()))iterator.remove();
    }
    public void clear(){entries.clear();}
    public boolean isEmpty(){return entries.isEmpty();}
    public int size(){return entries.size();}
    public TLongIterator iterator(){
        TLongIterator iterator=entries.iterator();
        return new TLongIterator(){
            public boolean hasNext(){return iterator.hasNext();}
            public long next(){return LodKeyHash.unmix(iterator.next());}
            public void remove(){iterator.remove();}
        };
    }
    @Override public boolean equals(Object other){return other==this||other instanceof LodLongSet set&&entries.equals(set.entries);}
    @Override public int hashCode(){return entries.hashCode();}
}

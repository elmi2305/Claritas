package makamys.neodymium.lod;

import java.util.Map;
import java.util.TreeMap;

/** Independent, bounded vertex allocator for one GPU page. Client thread only. */
final class LodPageRanges {
    final int capacity;
    private final TreeMap<Integer,Integer> free=new TreeMap<>();
    private int used,largest;
    LodPageRanges(int capacity){
        if(capacity<=0)throw new IllegalArgumentException("Invalid page capacity");
        this.capacity=capacity;free.put(0,capacity);largest=capacity;
    }
    int used(){return used;}
    int largestFree(){return largest;}
    int allocate(int count){
        if(count<=0)throw new IllegalArgumentException("Invalid vertex count");
        if(count>largest)return -1;
        for(Map.Entry<Integer,Integer> range:free.entrySet())if(range.getValue()>=count){
            int first=range.getKey(),length=range.getValue();free.remove(first);
            if(length>count)free.put(first+count,length-count);used+=count;
            if(length==largest){largest=0;for(int n:free.values())largest=Math.max(largest,n);}
            return first;
        }
        throw new IllegalStateException("Page free-range index disagrees with largest range");
    }
    void release(int first,int count){
        if(first<0||count<=0||(long)first+count>capacity||count>used)throw new IllegalArgumentException("Invalid released range");
        Map.Entry<Integer,Integer> lower=free.floorEntry(first),upper=free.ceilingEntry(first);
        if(lower!=null&&(long)lower.getKey()+lower.getValue()>first||upper!=null&&upper.getKey()<(long)first+count)
            throw new IllegalArgumentException("Released range overlaps free storage");
        used-=count;
        if(lower!=null&&lower.getKey()+lower.getValue()==first){first=lower.getKey();count+=lower.getValue();free.remove(lower.getKey());}
        Integer next=free.remove(first+count);if(next!=null)count+=next;
        free.put(first,count);largest=Math.max(largest,count);
    }
    void packed(int live){
        if(live<0||live>capacity)throw new IllegalArgumentException("Invalid packed size");
        used=live;largest=capacity-live;free.clear();if(largest>0)free.put(live,largest);
    }
}

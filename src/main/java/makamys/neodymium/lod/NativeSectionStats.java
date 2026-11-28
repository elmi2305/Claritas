package makamys.neodymium.lod;

import java.util.IdentityHashMap;
import java.util.function.ToIntFunction;

/** Main-thread counts over a native renderer membership, updated only for changed sections. */
public final class NativeSectionStats<T> {
    private final IdentityHashMap<T,Integer> states=new IdentityHashMap<>();
    private final NativeClipQueue<T> dirty=new NativeClipQueue<>();
    private Object membership;
    private final int[] counts=new int[3];
    public long fullPasses,sectionVisits;
    public void changed(T section){dirty.add(section);}
    public void opaqueVisibilityChanged(T section,boolean visible){
        Integer previous=states.get(section);
        if(previous!=null)update(section,previous,visible?2:1);
    }
    public void clear(){membership=null;states.clear();dirty.clear();java.util.Arrays.fill(counts,0);}
    public void refresh(T[] sections,ToIntFunction<T> classify){
        if(membership!=sections){
            clear();membership=sections;++fullPasses;
            for(T section:sections){int state=classify.applyAsInt(section);states.put(section,state);++counts[state];++sectionVisits;}
            return;
        }
        T section;
        while((section=dirty.poll())!=null){
            Integer previous=states.get(section);if(previous==null)continue;
            update(section,previous,classify.applyAsInt(section));
        }
    }
    private void update(T section,int previous,int state){
        ++sectionVisits;
        if(state==previous)return;
        --counts[previous];
        ++counts[state];
        states.put(section,state);
    }
    public int loaded(){return states.size();}
    public int count(int state){return counts[state];}
}

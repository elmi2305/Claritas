package makamys.neodymium.lod;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Main-thread changes to native section bounds or renderability, deduplicated by section identity. */
public final class NativeClipQueue<T> {
    private final ArrayDeque<T> pending=new ArrayDeque<>();
    private final Set<T> members=Collections.newSetFromMap(new IdentityHashMap<>());
    public void add(T section){if(section!=null&&members.add(section))pending.addLast(section);}
    public T poll(){T section=pending.pollFirst();if(section!=null)members.remove(section);return section;}
    public void clear(){pending.clear();members.clear();}
    public int size(){return pending.size();}
}

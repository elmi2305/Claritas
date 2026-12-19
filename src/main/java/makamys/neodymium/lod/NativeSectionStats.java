package makamys.neodymium.lod;

import java.util.IdentityHashMap;
import java.util.function.ToIntFunction;

/** Main-thread counts over a native renderer membership, updated only for changed sections. */
public final class NativeSectionStats<T> {
    private final ToIntFunction<T> sectionIndex;
    private final NativeClipQueue<T> dirty = new NativeClipQueue<>();
    private final int[] counts = new int[3];
    private T[] membership;
    private Object[] slots;
    private byte[] states;
    private IdentityHashMap<T, Integer> fallback;
    public long fullPasses, sectionVisits;

    public NativeSectionStats(ToIntFunction<T> sectionIndex) {
        this.sectionIndex = sectionIndex;
    }

    public void changed(T section) {
        dirty.add(section);
    }

    public void opaqueVisibilityChanged(T section, boolean visible) {
        if (membership == null) return;
        if (fallback == null) {
            int slot = memberSlot(section);
            if (slot >= 0) updateIndexed(slot, visible ? 2 : 1);
        } else {
            updateFallback(section, visible ? 2 : 1);
        }
    }

    public void clear() {
        membership = null;
        slots = null;
        states = null;
        fallback = null;
        dirty.clear();
        java.util.Arrays.fill(counts, 0);
    }

    public void refresh(T[] sections, ToIntFunction<T> classify) {
        if (membership != sections) {
            clear();
            membership = sections;
            ++fullPasses;
            initialize(sections, classify);
            return;
        }
        T section;
        while ((section = dirty.poll()) != null) {
            if (fallback == null) {
                int slot = memberSlot(section);
                if (slot >= 0) updateIndexed(slot, classify.applyAsInt(section));
            } else if (fallback.containsKey(section)) {
                updateFallback(section, classify.applyAsInt(section));
            }
        }
    }

    private void initialize(T[] sections, ToIntFunction<T> classify) {
        slots = new Object[sections.length];
        // The camera may reorder the render array. Section indices are set
        // when the renderer grid is created and survive sort and relocation.
        for (T section : sections) {
            int slot = sectionIndex.applyAsInt(section);
            if (slot < 0 || slot >= slots.length || slots[slot] != null) {
                slots = null;
                fallback = new IdentityHashMap<>(sections.length);
                break;
            }
            slots[slot] = section;
        }
        if (fallback == null) states = new byte[sections.length];
        for (T section : sections) {
            int state = classify.applyAsInt(section);
            if (fallback == null) states[sectionIndex.applyAsInt(section)] = (byte) state;
            else fallback.put(section, state);
            ++counts[state];
            ++sectionVisits;
        }
    }

    private int memberSlot(T section) {
        int slot = sectionIndex.applyAsInt(section);
        return slot >= 0 && slot < slots.length && slots[slot] == section ? slot : -1;
    }

    private void updateIndexed(int slot, int state) {
        int previous = states[slot];
        if (updateCounts(previous, state)) states[slot] = (byte) state;
    }

    private void updateFallback(T section, int state) {
        Integer previous = fallback.get(section);
        if (previous != null && updateCounts(previous, state)) fallback.put(section, state);
    }

    private boolean updateCounts(int previous, int state) {
        ++sectionVisits;
        if (state == previous) return false;
        --counts[previous];
        ++counts[state];
        return true;
    }

    public boolean indexed() {
        return slots != null;
    }

    public int loaded() {
        if (membership == null) return 0;
        return fallback == null ? membership.length : fallback.size();
    }

    public int count(int state) {
        return counts[state];
    }
}

package makamys.neodymium.lod;

import java.util.Arrays;

/** Save the useful optical zoom refinement already reached in recent directions at this world position. */
final class LodZoomViewTiers {
    static final int FIRST_TIER = 2;
    private static final int RECENT_VIEWS = 8;

    private record View(LodView.Facing facing, int tier) {}

    private final View[] history = new View[RECENT_VIEWS];
    private LodView.Facing active;
    private int nextSlot;
    private int resumedTier;

    static double target(double opticalZoom,boolean halfDetail){
        return halfDetail?Math.max(1,opticalZoom*.5):opticalZoom;
    }

    static double refinement(double opticalZoom,double terrainTarget,int tier){
        return opticalZoom/Math.min(terrainTarget,tier);
    }

    void clear() {
        if (active == null) return;
        active = null;
        nextSlot = 0;
        Arrays.fill(history, null);
    }

    boolean update(LodView lens, int activeTier) {
        if (!lens.hasZoomFacing()) return false;
        if (active == null) {
            active = lens.zoomFacing();
            return false;
        }
        // Compare successive views. A continuous pan can travel many viewport
        // widths while the terrain in each overlapping view stays refined.
        if (lens.sharesZoomFacing(active)) {
            active = lens.zoomFacing();
            return false;
        }

        int restore = -1;
        for (int i = 0; i < RECENT_VIEWS; ++i) {
            int slot = (nextSlot + RECENT_VIEWS - 1 - i) % RECENT_VIEWS;
            View previous = history[slot];
            if (previous != null && lens.sharesZoomFacing(previous.facing)) {
                restore = slot;
                break;
            }
        }
        resumedTier = restore < 0 ? FIRST_TIER : history[restore].tier;
        if (restore >= 0) history[restore] = null;
        if (activeTier > FIRST_TIER) {
            history[nextSlot] = new View(active, activeTier);
            nextSlot = (nextSlot + 1) % RECENT_VIEWS;
        }
        active = lens.zoomFacing();
        return true;
    }

    int resumedTier() {
        return resumedTier;
    }
}

package makamys.neodymium.lod;

/** Visible obligations at the current zoom tier, including both viewport edges. */
final class LodZoomTierReadiness {
    static final int BANDS = 4;
    private final int[] selected = new int[BANDS], unfinished = new int[BANDS];
    private int total, pending;
    private boolean incompleteNear;

    void add(int band, boolean ready, boolean near) {
        ++selected[band];
        ++total;
        if (!ready) {
            ++unfinished[band];
            ++pending;
            incompleteNear |= near;
        }
    }

    boolean complete() {
        return pending == 0;
    }

    boolean canAdvance() {
        if (!canStillAdvance(total)) return false;
        for (int band = 0; band < BANDS; ++band) {
            if (unfinished[band] * 10L > selected[band]) return false;
        }
        return true;
    }

    boolean canStillAdvance(int maximumSelected) {
        return !incompleteNear && pending * 100L <= maximumSelected * 6L;
    }

    int pending() { return pending; }
    int total() { return total; }
}

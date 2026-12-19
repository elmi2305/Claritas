package makamys.neodymium.lod;

public final class LodZoomTierReadinessCheck {
    private static LodZoomTierReadiness viewport(boolean nearHole, int... pending) {
        LodZoomTierReadiness readiness = new LodZoomTierReadiness();
        for (int band = 0; band < pending.length; ++band) {
            for (int tile = 0; tile < 100; ++tile) {
                readiness.add(band, tile >= pending[band], nearHole && band == 0 && tile == 0);
            }
        }
        return readiness;
    }

    public static void main(String[] args) {
        LodZoomTierReadiness complete = viewport(false, 0, 0, 0, 0);
        if (!complete.complete() || !complete.canAdvance()) throw new AssertionError("Complete tier blocked");
        LodZoomTierReadiness balanced = viewport(false, 10, 4, 4, 6);
        if (!balanced.canAdvance() || balanced.complete() || balanced.pending() != 24 || balanced.total() != 400)
            throw new AssertionError("Balanced 94% viewport blocked or misreported as complete");
        if (viewport(false, 11, 0, 0, 0).canAdvance()) throw new AssertionError("Viewport edge bypassed");
        if (viewport(false, 7, 6, 6, 6).canAdvance()) throw new AssertionError("Underfilled viewport advanced");
        if (viewport(true, 1, 0, 0, 0).canAdvance()) throw new AssertionError("Nearby obligation bypassed");
        LodZoomTierReadiness pending = new LodZoomTierReadiness();
        for (int tile = 0; tile < 6; ++tile) pending.add(2, false, false);
        if (!pending.canStillAdvance(100)) throw new AssertionError("Feasible partial scan stopped early");
        pending.add(2, false, false);
        if (pending.canStillAdvance(100)) throw new AssertionError("Impossible partial scan continued");
        System.out.println("PASS: zoom tier advance requires nearby coverage, 94% total readiness and 90% in each viewport band");
    }
}

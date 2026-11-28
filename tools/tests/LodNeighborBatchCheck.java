package makamys.neodymium.lod;

/** A publication batch must invalidate every neighbor before meshing resumes. */
public final class LodNeighborBatchCheck {
    public static void main(String[] args) {
        LodStore group = store();
        LodTile edited = group.getOrCreate(4, -2, 0, 0);
        LodTile neighbor = group.getOrCreate(4, -1, 0, 0);
        int oldVersion = neighbor.meshInputVersion;
        group.beginNeighborBatch();
        for (int i = 0; i < 32; ++i) group.markChanged(edited, true, i);
        require(edited.dataVersion == 32, "Own sample changes were deferred");
        require(neighbor.meshInputVersion == oldVersion, "Repeated writes bumped a neighbor during the batch");
        group.endNeighborBatch();
        require(neighbor.meshInputVersion == oldVersion + 1, "In-flight neighbor mesh was left valid");
        require(group.neighborInvalidationSignals == 32 && group.neighborInvalidationPasses == 1,
                "Repeated invalidations did not share one pass");
        group.markChanged(edited, true, 32);
        require(neighbor.meshInputVersion == oldVersion + 2, "An edit outside the batch was deferred");

        LodStore immediate = store();
        LodStore bounded = store();
        bounded.beginNeighborBatch();
        // More distinct tiles than the queue can hold, including a second write
        // to each source before the next set of neighbors becomes eligible.
        for (int z = -5; z < 5; ++z) {
            for (int x = -5; x < 5; ++x) {
                LodTile a = immediate.getOrCreate(4, x, z, 0);
                LodTile b = bounded.getOrCreate(4, x, z, 0);
                for (int sample = 0; sample < 16; ++sample) {
                    immediate.markChanged(a, true, sample);
                    bounded.markChanged(b, true, sample);
                }
            }
        }
        require(bounded.neighborInvalidationPasses > 0, "A large batch never drained before its bound");
        bounded.endNeighborBatch();
        for (LodTile a : immediate.tiles.valueCollection()) {
            LodTile b = bounded.tiles.get(a.key);
            require((a.meshInputVersion != 0) == (b.meshInputVersion != 0), "Neighbor invalidation set changed");
            require(a.dataVersion == b.dataVersion && !b.neighborInvalidationQueued, "Batch leaked state or dropped a sample");
        }
        require(bounded.neighborInvalidationPasses < immediate.neighborInvalidationPasses / 8,
                "Most repeated invalidations reached the neighbor map");
        System.out.println("PASS: bounded batches keep all same-level and adjacent-level mesh invalidations and leave no deferred work");
    }

    private static LodStore store() {
        LodStore store = new LodStore(region -> region.state = LodStore.REGION_LOADED, false);
        for (int level = 3; level <= 5; ++level)
            for (int z = -12; z <= 12; ++z)
                for (int x = -12; x <= 12; ++x) store.getOrCreate(level, x, z, 0);
        return store;
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}

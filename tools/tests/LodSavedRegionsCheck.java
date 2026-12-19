package makamys.neodymium.lod;

import java.nio.file.Files;
import java.nio.file.Path;

/** Check cached Anvil misses against real filesystem and native-provider state. */
public final class LodSavedRegionsCheck {
    public static void main(String[] args) throws Exception {
        Path save = Files.createTempDirectory("claritas-saved-regions-");
        Path region = save.resolve("region");
        Path missing = region.resolve("r.-1.-2.mca");
        Path present = region.resolve("r.0.-2.mca");
        try {
            Files.createDirectory(region);
            Files.createFile(present);
            LodVisitedRegions visited = new LodVisitedRegions();
            LodSavedRegions lookup = new LodSavedRegions(save.toFile(), visited, false);
            require(!lookup.hasFile(-32, -64), "Missing region reported present");
            for (int z = -64; z < -32; ++z) {
                for (int x = -32; x < 0; ++x) require(!lookup.hasFile(x, z), "Cached region reported present");
            }
            require(lookup.fileProbes() == 1 && lookup.cachedMisses() == 1024, "Repeated checks reached the filesystem");
            require(lookup.hasFile(0, -64), "Neighboring saved region hidden by cached miss");

            visited.markLoaded(-1, -33);
            require(!lookup.hasFile(-32, -64) && lookup.fileProbes() == 3, "Native visit left the miss cached");
            Files.createFile(missing);
            require(lookup.hasFile(-32, -64), "New native save hidden by old miss");
            LodSavedRegions reopened = new LodSavedRegions(save.toFile(), new LodVisitedRegions());
            require(reopened.hasFile(-32, -64) && reopened.cachedMisses() == 0, "New session hid existing terrain");

            LodSavedRegions untracked = new LodSavedRegions(save.toFile(), null);
            Files.delete(missing);
            require(!untracked.hasFile(-32, -64), "Untracked missing file reported present");
            Files.createFile(missing);
            require(untracked.hasFile(-32, -64) && untracked.fileProbes() == 2, "Untracked writes used a cached miss");
            Files.delete(missing);
            LodVisitedRegions indexedVisits = new LodVisitedRegions();
            LodSavedRegions indexed = new LodSavedRegions(save.toFile(), indexedVisits, true);
            require(!indexed.indexedUnvisitedMiss(-32, -64) && indexed.indexedFiles() < 0
                    && indexed.fileProbes() == 0, "Client lookup opened or inferred an unpublished index");
            require(!indexed.hasFile(-32, -64) && indexed.indexedFiles() == 1, "Missing region did not use the snapshot");
            require(indexed.indexedUnvisitedMiss(-32, -64), "Published absence unavailable to seed dispatch");
            require(!indexed.indexedUnvisitedMiss(0, -64), "Direct seed dispatch would hide an existing save");
            for (int x = 1; x < 4096; ++x)
                require(!indexed.hasFile(x * -32, 128), "Unvisited location outside the saved footprint reported present");
            require(indexed.fileProbes() == 0 && indexed.indexedMisses() == 4096, "Snapshot misses reached the filesystem");
            require(indexed.hasFile(0, -64) && indexed.fileProbes() == 1, "Snapshot hid pre-existing saved terrain");
            indexedVisits.markLoaded(-1, -33);
            require(!indexed.indexedUnvisitedMiss(-32, -64), "Native visit did not revoke direct admission");
            Files.createFile(missing);
            require(indexed.hasFile(-32, -64) && indexed.fileProbes() == 2, "Snapshot hid a newly saved native region");
            LodSavedRegions indexedReopen = new LodSavedRegions(save.toFile(), new LodVisitedRegions(), true);
            require(indexedReopen.hasFile(-32, -64) && indexedReopen.indexedFiles() == 2, "Snapshot was reused across world sessions");
            require(!indexedReopen.indexedUnvisitedMiss(-32, -64), "Direct admission ignored data saved before reopen");
            require(!lookup.indexedUnvisitedMiss(-64, -64) && !untracked.indexedUnvisitedMiss(-64, -64),
                    "Unqualified lookup exposed an unsupported snapshot");
            System.out.println("PASS: cached and indexed misses avoid filesystem probes while saved, newly visited and reopened terrain stay visible");
        } finally {
            Files.deleteIfExists(missing);
            Files.deleteIfExists(present);
            Files.deleteIfExists(region);
            Files.deleteIfExists(save);
        }
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}

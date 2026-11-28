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
            LodSavedRegions lookup = new LodSavedRegions(save.toFile(), visited);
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
            System.out.println("PASS: one Anvil file probe for a negative 32x32 chunk region; saved neighbors, native saves and reopen remain visible");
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

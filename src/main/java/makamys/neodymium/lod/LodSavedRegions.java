package makamys.neodymium.lod;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

/** I/O-thread cache of missing Anvil files for one integrated overworld session. */
final class LodSavedRegions {
    private static final int CACHE_SIZE = 1 << 14;
    // Region coordinates use at most 27 signed bits.
    private static final long EMPTY = Long.MIN_VALUE;

    private final File directory;
    private final LodVisitedRegions visited;
    private final long[] missing;
    private volatile long fileProbes, cachedMisses;

    LodSavedRegions(File saveDirectory, LodVisitedRegions visited) {
        directory = new File(saveDirectory, "region");
        this.visited = visited;
        missing = visited == null ? null : new long[CACHE_SIZE];
        if (missing != null) Arrays.fill(missing, EMPTY);
    }

    boolean hasFile(int chunkX, int chunkZ) {
        int regionX = chunkX >> 5, regionZ = chunkZ >> 5;
        long key = LodMath.chunkKey(regionX, regionZ);
        int slot = (int)LodKeyHash.mix(key) & (CACHE_SIZE - 1);
        boolean unvisited = visited != null && !visited.mightHaveLoaded(chunkX, chunkZ);
        if (unvisited && missing[slot] == key) {
            ++cachedMisses;
            return false;
        }

        ++fileProbes;
        // Avoid opening an absent file through RegionFileCache, which creates it.
        File file = new File(directory, "r." + regionX + "." + regionZ + ".mca");
        if (file.isFile()) return true;
        // Only the native provider can add saved chunks during this session.
        // Its monotonic marker is set before loading, creating or saving them.
        if (unvisited && Files.notExists(file.toPath())) missing[slot] = key;
        return false;
    }

    long fileProbes() { return fileProbes; }
    long cachedMisses() { return cachedMisses; }
}

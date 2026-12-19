package makamys.neodymium.lod;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;

/** Cache of missing Anvil files for one integrated Overworld session. */
final class LodSavedRegions {
    private static final int CACHE_SIZE = 1 << 14;
    private static final boolean INDEX_SAVED_REGIONS =
            Boolean.parseBoolean(System.getProperty("neodymium.lod.indexSavedRegions", "true"));
    private static final int MAX_SNAPSHOT_FILES = 2 * CACHE_SIZE;
    private static final long SNAPSHOT_BUDGET_NANOS = 25_000_000L;
    // Region coordinates use at most 27 signed bits.
    private static final long EMPTY = Long.MIN_VALUE;

    private final File directory;
    private final LodVisitedRegions visited;
    private final long[] missing;
    private volatile long fileProbes, cachedMisses;
    private boolean snapshotPending;
    // Built on the I/O thread and immutable after publication.
    private volatile LodLongSet savedAtStart;
    private volatile int indexedFiles = -1;
    private volatile long indexedMisses;

    LodSavedRegions(File saveDirectory, LodVisitedRegions visited) {
        this(saveDirectory, visited, INDEX_SAVED_REGIONS);
    }

    LodSavedRegions(File saveDirectory, LodVisitedRegions visited, boolean index) {
        directory = new File(saveDirectory, "region");
        this.visited = visited;
        snapshotPending = index && visited != null;
        missing = visited == null ? null : new long[CACHE_SIZE];
        if (missing != null) Arrays.fill(missing, EMPTY);
    }

    boolean hasFile(int chunkX, int chunkZ) {
        if (snapshotPending) {
            snapshotPending = false;
            savedAtStart = snapshotDirectory(directory.toPath());
            if (savedAtStart != null) indexedFiles = savedAtStart.size();
        }
        int regionX = chunkX >> 5, regionZ = chunkZ >> 5;
        long key = LodMath.chunkKey(regionX, regionZ);
        boolean unvisited = visited != null && !visited.mightHaveLoaded(chunkX, chunkZ);
        // A region absent at startup can only become authoritative after a native visit.
        // Present and visited regions must still follow the existing filesystem path.
        if (unvisited && absentFromSnapshot(key)) {
            ++indexedMisses;
            return false;
        }
        int slot = (int)LodKeyHash.mix(key) & (CACHE_SIZE - 1);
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

    /** Use only the published index. Never start a disk lookup on the client. */
    boolean indexedUnvisitedMiss(int chunkX, int chunkZ) {
        return visited != null
                && absentFromSnapshot(LodMath.chunkKey(chunkX >> 5, chunkZ >> 5))
                && !visited.mightHaveLoaded(chunkX, chunkZ);
    }

    /** True iff every sampled chunk of this tile lies in unvisited, unsaved regions. */
    boolean indexedUnvisitedTile(int level, int tx, int tz) {
        LodLongSet index = savedAtStart;
        if (visited == null || index == null) return false;
        if (level <= 5) {
            int minCx = tx << level, maxCx = minCx + (1 << level) - 1;
            int minCz = tz << level, maxCz = minCz + (1 << level) - 1;
            int minRx = minCx >> 5, maxRx = maxCx >> 5;
            int minRz = minCz >> 5, maxRz = maxCz >> 5;
            for (int rz = minRz; rz <= maxRz; ++rz) {
                for (int rx = minRx; rx <= maxRx; ++rx) {
                    if (index.contains(LodMath.chunkKey(rx, rz))
                            || visited.mightHaveLoaded(rx << 5, rz << 5)) return false;
                }
            }
            return true;
        }
        for (int b = 0; b < LodMath.CELLS; ++b) {
            int cz = LodMath.coarseSampleChunk(level, tz, b);
            for (int a = 0; a < LodMath.CELLS; ++a) {
                int cx = LodMath.coarseSampleChunk(level, tx, a);
                if (index.contains(LodMath.chunkKey(cx >> 5, cz >> 5))
                        || visited.mightHaveLoaded(cx, cz)) return false;
            }
        }
        return true;
    }

    private boolean absentFromSnapshot(long key) {
        LodLongSet index = savedAtStart;
        return index != null && !index.contains(key);
    }

    private static LodLongSet snapshotDirectory(Path directory) {
        LodLongSet saved = new LodLongSet();
        long start = System.nanoTime();
        try (var paths = Files.newDirectoryStream(directory)) {
            int files = 0;
            for (Path path : paths) {
                if (++files > MAX_SNAPSHOT_FILES || System.nanoTime() - start >= SNAPSHOT_BUDGET_NANOS)
                    return null;
                String name = path.getFileName().toString();
                int separator = name.indexOf('.', 2), end = name.length() - 4;
                if (separator < 3 || separator >= end - 1 || !name.regionMatches(true, 0, "r.", 0, 2)
                        || !name.regionMatches(true, end, ".mca", 0, 4)) continue;
                try {
                    int x = Integer.parseInt(name, 2, separator, 10);
                    int z = Integer.parseInt(name, separator + 1, end, 10);
                    saved.add(LodMath.chunkKey(x, z));
                } catch (NumberFormatException ignored) {
                    // This name cannot supply a canonical Anvil region.
                }
            }
            return saved;
        } catch (NoSuchFileException missingDirectory) {
            return Files.notExists(directory) ? saved : null;
        } catch (IOException | DirectoryIteratorException unavailable) {
            return null;
        }
    }

    long fileProbes() { return fileProbes; }
    long cachedMisses() { return cachedMisses; }
    int indexedFiles() { return indexedFiles; }
    long indexedMisses() { return indexedMisses; }
    LodVisitedRegions visitedRegions() { return visited; }
}

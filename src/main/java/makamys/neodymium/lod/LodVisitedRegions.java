package makamys.neodymium.lod;

import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Records Anvil regions touched by a server chunk provider. Bits remain set for the
 * provider's lifetime, including while an unloaded chunk's save is pending.
 * Hash collisions conservatively send requests through the normal server path.
 */
public final class LodVisitedRegions {
    private static final int WORDS = 4096;
    private final AtomicLongArray visited = new AtomicLongArray(WORDS);

    public void markLoaded(int chunkX, int chunkZ) {
        int index = index(chunkX, chunkZ);
        int word = index >>> 6;
        long mask = 1L << (index & 63);
        long bits = visited.get(word);
        while ((bits & mask) == 0 && !visited.compareAndSet(word, bits, bits | mask)) {
            bits = visited.get(word);
        }
    }

    boolean mightHaveLoaded(int chunkX, int chunkZ) {
        int index = index(chunkX, chunkZ);
        return (visited.get(index >>> 6) & (1L << (index & 63))) != 0;
    }

    private static int index(int chunkX, int chunkZ) {
        return (int)LodKeyHash.mix(LodMath.chunkKey(chunkX >> 5, chunkZ >> 5)) & ((WORDS << 6) - 1);
    }
}

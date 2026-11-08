package makamys.neodymium.lod;

import java.util.Iterator;
import java.util.ListIterator;
import net.minecraft.src.ChunkCoordIntPair;
import net.minecraft.src.ChunkProviderServer;

/** Leaves chunks in the send queue until all four decoration contributors are ready. */
public final class PopulatedChunkIterator implements Iterator<ChunkCoordIntPair> {
    private final ListIterator<ChunkCoordIntPair> chunks;
    private final ChunkProviderServer provider;

    public PopulatedChunkIterator(ListIterator<ChunkCoordIntPair> chunks, ChunkProviderServer provider) {
        this.chunks = chunks;
        this.provider = provider;
    }

    @Override
    public boolean hasNext() {
        // The server's send loop calls hasNext, next and remove in that order.
        while (chunks.hasNext()) {
            ChunkCoordIntPair coord = chunks.next();
            if (coord == null || populationReady(coord)) {
                chunks.previous();
                return true;
            }
        }
        return false;
    }

    private boolean populationReady(ChunkCoordIntPair coord) {
        // Decoration extends into the positive quadrant of each contributor.
        for (int z = coord.chunkZPos - 1; z <= coord.chunkZPos; z++) {
            for (int x = coord.chunkXPos - 1; x <= coord.chunkXPos; x++) {
                if (!provider.chunkExists(x, z) || !provider.provideChunk(x, z).isTerrainPopulated) return false;
            }
        }
        return true;
    }

    @Override
    public ChunkCoordIntPair next() { return chunks.next(); }

    @Override
    public void remove() { chunks.remove(); }
}

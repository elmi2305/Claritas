package makamys.neodymium.lod;

import net.minecraft.src.Chunk;
import net.minecraft.src.WorldChunkManager;

/** Access to state supplied by the Claritas mixins. */
public final class LodHooks {
    private LodHooks() {}

    public static long terrainRevision;
    public static long clientDataRevision;
    public static long emptyRebuildsSkipped;

    public static long version(Chunk chunk) {
        return ((ChunkData) chunk).claritas$dataVersion();
    }

    public interface DisplayList {
        void claritas$setCamera(double x, double y, double z);
    }

    public interface ChunkData { long claritas$dataVersion(); }
    public interface Section { boolean claritas$drawable(Chunk chunk); }
    public interface Lightmap { int claritas$lightmapTexture(); }
    public interface Frustum { boolean claritas$snapshot(double[] previous); }
    public interface LightCache { void claritas$cacheLight(int x, int y, int z); }
    public interface RenderView {
        int claritas$columnCount();
        Chunk claritas$chunk(int column);
        boolean claritas$drawableColumn(int x, int z, int minHeight, int maxHeight);
        long claritas$viewRevision();
        void claritas$updateStats();
    }
    public interface Generator {
        void setLodBiomeManager(WorldChunkManager manager);
        void setLodSeed(long seed);
        LodSample sampleLodSparseSurface(int x, int z, int level);
        boolean sampleLodTerrainTop(int x, int z, short[] heights, byte[] biomes, boolean[] thin);
    }
}

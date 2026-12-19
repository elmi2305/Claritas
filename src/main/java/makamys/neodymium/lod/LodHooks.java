package makamys.neodymium.lod;

import net.minecraft.src.Chunk;
import net.minecraft.src.WorldChunkManager;

/** Access to state supplied by the Claritas mixins. */
public final class LodHooks {
    private LodHooks() {}

    public static long terrainRevision;
    public static long clientDataRevision;
    public static long emptyRebuildsSkipped;

    public static void clipChanged(net.minecraft.src.WorldRenderer section){
        net.minecraft.src.Minecraft mc=net.minecraft.src.Minecraft.getMinecraft();
        if(mc!=null&&mc.renderGlobal instanceof RenderView view)view.claritas$queueClip(section);
    }

    public static long version(Chunk chunk) {
        return ((ChunkData) chunk).claritas$dataVersion();
    }

    public interface DisplayList {
        void claritas$setCamera(double x, double y, double z);
    }

    public interface ChunkData { long claritas$dataVersion(); }
    public interface ServerResidency { LodVisitedRegions claritas$visitedRegions(); }
    public interface Section {
        boolean claritas$drawable(Chunk chunk);
        default void claritas$clip(net.minecraft.src.ICamera camera,long viewStamp){((net.minecraft.src.WorldRenderer)this).updateInFrustum(camera);}
    }
    public interface Lightmap { int claritas$lightmapTexture(); }
    public interface Frustum {
        boolean claritas$snapshot(double[] previous);
        default boolean claritas$curvedSectionVisible(net.minecraft.src.AxisAlignedBB box, double eyeHeight) {
            return ((net.minecraft.src.ICamera)this).isBoundingBoxInFrustum(box);
        }
    }
    public interface LightCache { void claritas$cacheLight(int x, int y, int z); }
    public interface RenderView {
        default void claritas$queueClip(net.minecraft.src.WorldRenderer section){}
        int claritas$columnCount();
        Chunk claritas$chunk(int column);
        boolean claritas$drawableColumn(Chunk chunk);
        boolean claritas$occlusionReady();
        default boolean claritas$occlusionColumnReady(int cx,int cz){return claritas$occlusionReady();}
        default boolean claritas$occlusionColumnReady(int cx,int cz,int minY,int maxY){return claritas$occlusionColumnReady(cx,cz);}
        default boolean claritas$occlusionVolumeReady(int minCx,int maxCx,int minCz,int maxCz,int minY,int maxY){return claritas$occlusionReady();}
        default void claritas$beginOcclusionBatch(){}
        default void claritas$endOcclusionBatch(){}
        long claritas$viewRevision();
        void claritas$updateStats();
    }
    public interface Generator {
        void setLodBiomeManager(WorldChunkManager manager);
        void setLodSeed(long seed);
        LodSample sampleLodSparseSurface(int x, int z, int level);
        LodSparseTerrain prepareLodSparseTerrain(int x,int z,int level,long seed);
        LodNoiseModel lodNoiseModel(long seed);
        net.minecraft.src.NoiseGeneratorOctaves lodStoneNoise();
        boolean sampleLodTerrainTop(int x, int z, short[] heights, byte[] biomes, boolean[] thin);
    }
}

/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import makamys.neodymium.util.FrustumHelper;
import net.minecraft.src.*;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.vector.Matrix4f;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static makamys.neodymium.lod.LodMath.*;

/**
 * Level-of-detail rendering of distant terrain.
 * <p>
 * Pipeline: chunk columns are reduced to {@link LodSample}s (top surface per block column) from three
 * sources, cheapest first: chunks the client has loaded, chunks saved in the singleplayer world, and
 * (singleplayer) a background terrain generator on the server thread. Samples are reduced into a
 * pyramid of 16x16-cell {@link LodTile}s (cell size {@code 2^level} blocks) that is cached on disk.
 * Every few ticks a quadtree of tiles is selected around the camera: a tile is split while its cells
 * would be larger than {@code distance / lodQuality} blocks, so the on-screen size of a cell stays
 * roughly constant and detail falls off gradually with distance. Selected tiles are meshed on worker
 * threads and drawn with one multi-draw call before the real terrain, which then covers them wherever
 * real chunk meshes exist (a per-chunk mask discards LOD fragments there).
 */
public final class LodManager {
    private long lastClientTick, maskRevision=Long.MIN_VALUE;
    private int maskCameraX=Integer.MIN_VALUE,maskCameraZ;
    private boolean maskFlatOverhead;
    public static int pending() {
        LodManager m=instance;if(m==null)return Config.lodEnabled?1:0;
        if(m.gpuFailed)return Integer.MAX_VALUE;
        if(m.flatProfile!=null && !m.flatIndexReady)return 1;
        int n=m.ioOutstanding.get()+m.meshOutstanding.get()+LodGenerator.queued.get()+LodGenerator.sparseOutstanding.get()+m.mainQueue.size()+m.meshResults.size()+m.dirtyClientChunks.size();
        n+=m.flatRequests.size();
        for(LodTile t:m.leaves)if(!t.covered&&(!t.isCompleteFor()||!t.hasMesh()||t.meshedVersion!=t.meshInputVersion))++n;
        return n;
    }

    /** Visual captures may retain a completed mesh while live block edits rebuild it.
     * Initial terrain and refinement still take priority. */
    public static boolean visualReady() {
        LodManager m=instance;if(m==null || !m.gpuReady || m.gpuFailed || m.coverage<Config.lodDistance*16)return false;
        if(m.flatProfile!=null&&(!m.flatIndexReady||!m.flatRequests.isEmpty()))return false;
        for(LodTile t:m.leaves)if(!t.covered && (!t.isCompleteFor()||!t.hasMesh()||!t.meshGood))return false;
        if(m.flatProfile!=null)for(LodTile t:m.leaves)
            if(!t.covered&&t.meshedVersion!=t.meshInputVersion)return false;
        return true;
    }
    public static Map<String,Object> statistics() {
        Map<String,Object> s=new LinkedHashMap<>();LodManager m=instance;
        s.put("enabled",m!=null&&Config.lodEnabled);s.put("radiusBlocks",Config.lodDistance*16);
        if(m!=null)s.put("worldType",m.world.getWorldInfo().getTerrainType().getWorldTypeName());
        if(m!=null&&m.flatProfile!=null){s.put("flatUniformFallback",true);s.put("flatSurfaceHeight",m.flatProfile.surfaceHeight());
            s.put("flatSavedChunks",m.flatSaved.size());s.put("flatSavedPending",m.flatRequests.size());s.put("flatIndexReady",m.flatIndexReady);}
        if(m!=null&&m.flatProfile!=null){
            s.put("flatOverrideChunks",m.flatOverrides.size());s.put("flatHighestSampledSurface",m.flatHighestSurface);
            int[] detailLevels=new int[FlatLodProfile.MAX_DETAIL_LEVEL+1];
            for(long key:m.flatOverrides){
                int level=m.generationLevel(chunkKeyX(key),chunkKeyZ(key));
                if(level>=0 && level<detailLevels.length)++detailLevels[level];
            }
            s.put("flatOverridesPerLevel",detailLevels);
        }
        s.put("requestedRadiusBlocks",LodSettings.radius());s.put("radiusLimited",false);
        s.put("qualityVersion",m!=null&&m.flatProfile!=null?"blocky-flat-profile-v2":"blocky-near-tree-v11");s.put("lodQuality",Config.lodQuality);
        if(m!=null){int detailed=0;for(LodTile t:m.drawTiles)if(t.vegetation!=null)++detailed;s.put("detailedTreeTiles",detailed);}
        s.put("distanceDetailScale",distanceDetailScale());s.put("effectiveLodQuality",Config.lodQuality*distanceDetailScale());
        if(m!=null){s.put("farSelectionQuality",m.selectionFarQuality);s.put("oneBlockBand",m.nearOne);
            s.put("twoBlockBand",m.nearTwo);s.put("fourBlockBand",m.nearFour);}
        if(m!=null){s.put("nearPriorityRequests",m.nearPriorityRequests);s.put("backgroundRequests",m.backgroundRequests);}
        s.put("sparseSurfaceSamples",LodGenerator.sparseSamples.get());s.put("densityWorkerPending",LodGenerator.sparseOutstanding.get());
        s.put("isolatedDensityChecks",LodGenerator.isolationSamples.get());s.put("isolatedDensityMismatches",LodGenerator.isolationMismatches.get());
        s.put("nativeMeshingDeferred",nativeBeyondView());
        s.put("generatedSamples",LodGenerator.generated.get());s.put("generationSeconds",LodGenerator.generationNanos.get()/1e9);
        if(m!=null)s.put("depthTargetBytes",m.gpu.depthBytes());
        if(m!=null){s.put("epoch",m.epoch);s.put("anchorX",m.anchorX);s.put("anchorZ",m.anchorZ);}
        if(m!=null){s.put("selectionRevisions",m.selectionRevisions);s.put("selectionChangedAreaBlocks",m.selectionChangedArea);}
        if(m!=null){double area=0,exact=0,good=0;int complete=0;
            for(LodTile t:m.leaves){double w=(double)(1<<t.level)*(1<<t.level);area+=CELL_COUNT*w;exact+=t.exact*w;good+=t.goodCells()*w;if(t.isCompleteFor())++complete;}
            s.put("selectedTiles",m.leaves.size());s.put("completeTiles",complete);
            s.put("exactAreaPercent",area==0?0:100*exact/area);s.put("goodAreaPercent",area==0?0:100*good/area);
            s.put("leavesPerLevel",m.statLeavesPerLevel.clone());}
        s.put("surfaceOnlyGenerator",Config.lodSurfaceGenerator&&!LodGenerator.surfaceDisabled);
        s.put("surfaceSamples",LodGenerator.surfaceSamples);s.put("surfaceFallbacks",LodGenerator.surfaceFallbacks);
        s.put("surfaceValidatedColumns",LodGenerator.surfaceValidatedColumns);s.put("surfaceMismatches",LodGenerator.surfaceMismatches);
        if(m!=null){s.put("nativeFringeOnLod",m.heldNativeColumns.size());s.put("clientSurfaceRefreshes",m.clientRefreshes);s.put("furthestVisibleTileBlocks",m.statFurthestVisible);}
        if(m!=null){int x=(int)Math.floor(m.camX),z=(int)Math.floor(m.camZ);
            s.put("cameraNativeHeld",m.heldNativeColumns.contains(chunkKey(x>>4,z>>4)));
            s.put("cameraSurfaceHeight",m.world.getHeightValue(x,z));}
        s.put("optimizationVersion","direction-buckets-native-q6-v6");s.put("optimizations",Config.lodOptimize);s.put("diskCache",Config.lodDiskCache);
        s.put("pending",pending());s.put("edgeFogShader",true);s.put("upstream","5aee3d831c0fd5f048fc7f10ee2be85942b58ea0");
        if(m!=null){s.put("surfaceChunks",m.store.tiles.size());s.put("drawnChunks",m.statDrawnTiles);s.put("drawnTriangles",m.gpu.indexed()?m.gpu.submittedVertices/2:m.statDrawnVertices/3);s.put("selectedTriangles",m.gpu.triangleCount(m.statDrawnVertices));s.put("submittedVertices",m.gpu.submittedVertices);s.put("submittedDraws",m.gpu.submittedDraws);s.put("selectedVertices",m.statDrawnVertices);s.put("nativeHandoffs",m.statMaskFull);s.put("loadingFallbacks",m.statMaskPartial);s.put("gpuBytes",m.gpu.usedBytes());s.put("gpuCapacityBytes",m.gpu.capacityBytes());s.put("samples",m.statSamplesApplied);s.put("coverage",m.coverage);s.put("ioPending",m.ioOutstanding.get());s.put("meshPending",m.meshOutstanding.get());s.put("generationPending",LodGenerator.queued.get());}
        if(m!=null){s.put("indexedQuads",m.gpu.indexed());s.put("gpuIndexBytes",m.gpu.indexBytes());s.put("gpuCommandBytes",m.gpu.commandBytes());s.put("commandBuilds",m.gpu.commandBuilds);s.put("commandReuses",m.gpu.commandReuses);s.put("compactions",m.gpu.compactions);s.put("meshFailures",m.statMeshFailures);}
        return s;
    }
    public static void captureBeforeUnload(Chunk c) {
        LodManager m=instance;if(m!=null&&c.worldObj==m.world&&!c.isEmpty()&&LodHooks.version(c)!=0&&LodColors.isReady())m.captureClientSample(c);
    }
    public static void prepareNativeMask() {
        LodManager m=instance;if(m==null||!Config.lodEnabled)return;
        Minecraft mc=Minecraft.getMinecraft();int cx=(int)Math.floor(mc.renderViewEntity.posX)>>4,cz=(int)Math.floor(mc.renderViewEntity.posZ)>>4;
        long revision=LodHooks.terrainRevision+LodHooks.clientDataRevision;
        boolean flatOverhead=m.useFlatOverheadLod();
        if(revision==m.maskRevision&&cx==m.maskCameraX&&cz==m.maskCameraZ&&flatOverhead==m.maskFlatOverhead)return;
        m.maskCameraX=cx;m.maskCameraZ=cz;m.maskFlatOverhead=flatOverhead;beginFrameMask();
        Set<Long> held=new HashSet<>(),present=new HashSet<>();
        for(int i=0;i<((LodHooks.RenderView) mc.renderGlobal).claritas$columnCount();++i){Chunk c=((LodHooks.RenderView) mc.renderGlobal).claritas$chunk(i);if(c==null||c.isEmpty()||LodHooks.version(c)==0)continue;
            long key=chunkKey(c.xPosition,c.zPosition);present.add(key);
            boolean neighbors=hasNeighborData(c.xPosition,c.zPosition);
            boolean ready=(neighbors||m.nativeOwners.get(key)==c)
                    &&((LodHooks.RenderView) mc.renderGlobal).claritas$drawableColumn(c.xPosition,c.zPosition,0,c.getTopFilledSegment()+15);
            if(ready)m.nativeOwners.put(key,c);else m.nativeOwners.remove(key);
            // A half-built column can already contain water: drawing that over the
            // complete LOD water composites it twice and makes a bright loading band.
            // A surface proxy cannot stand in for the volume the camera is in.
            // Keep available native sections around the player during join and teleport.
            boolean local=Math.max(Math.abs(c.xPosition-cx),Math.abs(c.zPosition-cz))<=2;
            boolean useLod=(flatOverhead || (!local && !ready)) && m.hasDrawnLod(c.xPosition,c.zPosition);
            if(useLod)held.add(key);
            markRealChunkDrawn(c.xPosition,c.zPosition,ready&&!useLod);}
        m.nativeOwners.keySet().retainAll(present);
        endFrameMask();
        // Unload marks the section dirty, but its uploaded native mesh can
        // survive until the rebuild. Exclude absent columns from the same
        // draw list that supplies the LOD mask, even while retiring those meshes.
        present.removeAll(held);
        if(!present.equals(m.nativeDrawColumns)) {
            m.nativeDrawColumns=present;
            ++LodHooks.terrainRevision;
        }
        m.heldNativeColumns.clear();m.heldNativeColumns.addAll(held);
        m.maskRevision=LodHooks.terrainRevision+LodHooks.clientDataRevision;
    }
    private static LodManager instance;
    /** Debug: keep everything (incl. the pushed-out fog) but don't draw LOD terrain. */
    private static final boolean DEBUG_NO_DRAW = Boolean.getBoolean("neodymium.lod.debugNoDraw");
    private static final AtomicInteger EPOCHS = new AtomicInteger();

    private static final long SELECT_INTERVAL_MS = 400;
    private static final long REGION_EVICT_MS = 20_000;
    private static final long SAVE_INTERVAL_MS = 20_000;
    private static final int MAX_IO_OUTSTANDING = 256;
    private static final int MAX_GEN_OUTSTANDING = 192;
    private static final int MAX_MESH_OUTSTANDING = 48;
    private static final long MESH_REBUILD_MIN_MS = 750;

    private final World world;
    private final int dimension;
    private final int epoch;
    private final File cacheDir;  // null = no disk cache
    private final File saveDir;   // null = no world save access (multiplayer)
    private final boolean canGenerate;
    private final boolean decorateSamples;
    private final FlatLodProfile flatProfile;
    private boolean flatIndexReady;
    private final Set<Long> flatSaved=new HashSet<>(),flatPending=new HashSet<>(),flatDetailTiles=new HashSet<>();
    private final Set<Long> flatOverrides=new HashSet<>();
    private int flatHighestSurface;
    private final List<Long> flatRequests=new ArrayList<>();

    final LodStore store;
    private final LodGpu gpu = new LodGpu();
    private boolean gpuReady, gpuFailed;

    private final ThreadPoolExecutor ioExec;
    private final ThreadPoolExecutor meshExec;
    private final ThreadLocal<LodMesher> meshers = ThreadLocal.withInitial(LodMesher::new);
    private final ConcurrentLinkedQueue<Runnable> mainQueue = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<LodMesher.Result> meshResults = new ConcurrentLinkedQueue<>();
    private final AtomicInteger ioOutstanding = new AtomicInteger();
    private final AtomicInteger meshOutstanding = new AtomicInteger();
    private final AtomicLong seq = new AtomicLong();

    /** chunk key -> time requested (ms). Negative = unavailable until -time. */
    private final HashMap<Long, Long> requested = new HashMap<>();
    private final LinkedHashSet<Long> dirtyClientChunks = new LinkedHashSet<>();
    private final Set<Long> clientSamples = new HashSet<>();
    private final Map<Long,short[]> clientSurfaceBottom = new HashMap<>();
    private final Set<Long> heldNativeColumns = new HashSet<>();
    private final Map<Long,Chunk> nativeOwners=new HashMap<>();
    private Set<Long> nativeDrawColumns=Collections.emptySet();
    private final Set<Long> drawTileKeys = new HashSet<>();
    private final Set<Long> splitTiles = new HashSet<>();
    private long clientRefreshes;
    private long neighborRevision=Long.MIN_VALUE;
    private final Map<Long,Boolean> neighborData=new HashMap<>();

    /** Draw the loaded columns assigned to native terrain for this frame. */
    public static boolean useNativeColumn(int cx, int cz) {
        return !Config.lodEnabled || instance == null || instance.nativeDrawColumns.contains(chunkKey(cx, cz));
    }

    private boolean hasDrawnLod(int cx, int cz) {
        for (int l=0; l<=MAX_LEVEL; ++l) {
            long key=tileKey(l,cx>>l,cz>>l);
            if(drawTileKeys.contains(key)) {
                LodTile t=store.tiles.get(key);
                if(t!=null && !t.covered && t.hasMesh() && t.meshGood) {
                    if(t.meshComplete) return true;
                    // A partial tile can already draw this entire chunk. Use
                    // the uploaded version's cells before letting native water
                    // draw over the LOD water in that chunk.
                    if(t.meshedVersion==t.meshInputVersion && coversChunk(t,cx,cz))return true;
                }
            }
        }
        return false;
    }

    private static boolean coversChunk(LodTile tile,int cx,int cz) {
        int cells=Math.max(1,CELLS>>tile.level);
        int x=((cx-(tile.tx<<tile.level))*CELLS)>>tile.level;
        int z=((cz-(tile.tz<<tile.level))*CELLS)>>tile.level;
        for(int dz=0;dz<cells;++dz) {
            for(int dx=0;dx<cells;++dx) {
                int i=(z+dz)*CELLS+x+dx;
                if((tile.flags[i]&LodTile.KNOWN)==0 || tile.height[i]<=0)return false;
            }
        }
        return true;
    }

    private final List<LodTile> leaves = new ArrayList<>();
    private final List<LodTile> visible = new ArrayList<>();
    /**
     * What is drawn: the wanted {@link #leaves}, except where a leaf has no usable mesh yet. There its parent
     * (or its children) is drawn instead, so moving never opens holes while finer tiles are built.
     */
    private final List<LodTile> drawTiles = new ArrayList<>();
    private long lastFogNanos;
    private final FrustumHelper frustum = new FrustumHelper();
    private final Matrix4f mvMat = new Matrix4f(), projMat = new Matrix4f(), mvpMat = new Matrix4f();
    private final FloatBuffer fogColorBuf = BufferUtils.createFloatBuffer(16);
    private final float[] fogColor = new float[4];

    private double camX, camY, camZ;
    private volatile int generationCenterX,generationCenterZ;
    private volatile double generationHeight;
    private volatile Set<Long> generationLeaves=Collections.emptySet();
    private long selectionRevisions;
    private long nearPriorityRequests,backgroundRequests;
    private double selectionQuality;
    private double selectionFarQuality,nearOne,nearTwo,nearFour;
    private double selectionChangedArea;
    /** Coarse generated samples are never admitted to finer cells. Existing/saved terrain wins. */
    int generationLevel(int cx,int cz) {
        Set<Long> selected=generationLeaves;
        for(int l=0;l<=MAX_LEVEL;++l)if(selected.contains(tileKey(l,cx>>l,cz>>l)))return l;
        return -1;
    }
    boolean sparseAtLevel(int level){return level>=3 || generationHeight>512 && level>=2;}
    boolean highAltitude(){return generationHeight>512;}
    boolean useSurfaceGenerator(int cx,int cz) {
        return Math.max(Math.abs(cx-generationCenterX),Math.abs(cz-generationCenterZ))>=24;
    }
    /** Distance of the real terrain's far clipping plane (last frame). */
    private float realFar = Float.MAX_VALUE;
    private double lastSelectX = Double.NaN, lastSelectZ;
    private long lastSelectMs, lastEvictMs, lastSaveMs;
    private int anchorX, anchorZ;
    private boolean frameDrawn;
    /** Distance up to which LOD terrain has data; the fog is pushed out to (at most) here. */
    private float coverage, fogEnd = -1;

    // Stats
    private double statRenderMicros, statTickMicros;
    private int statDrawnTiles, statDrawnVertices;
    private double statFurthestVisible;
    private long statSamplesApplied, statMeshFailures;
    private final int[] statLeavesPerLevel = new int[MAX_LEVEL + 1];

    private LodManager(World world, File cacheDir, File saveDir, boolean canGenerate,WorldInfo terrainInfo) {
        this.world = world;
        this.dimension = world.provider.dimensionId;
        this.epoch = EPOCHS.incrementAndGet();
        this.cacheDir = cacheDir;
        this.saveDir = saveDir;
        this.canGenerate = canGenerate;
        FlatGeneratorInfo flat=terrainInfo.getTerrainType()==WorldType.FLAT
                ?FlatGeneratorInfo.createFlatGeneratorFromString(terrainInfo.getGeneratorOptions()):null;
        this.decorateSamples=flat==null||flat.getWorldFeatures().containsKey("decoration");
        this.flatProfile=flat!=null&&!decorateSamples?new FlatLodProfile(flat):null;
        this.store = new LodStore(this::loadRegion, flatProfile!=null);
        this.ioExec = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new PriorityBlockingQueue<>(), daemon("Neodymium LOD IO"));
        int meshThreads = Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() / 3));
        this.meshExec = new ThreadPoolExecutor(meshThreads, meshThreads, 30, TimeUnit.SECONDS, new PriorityBlockingQueue<>(), daemon("Neodymium LOD Mesher"));
        LodGenerator.reset(this, epoch, dimension);
        if(flatProfile!=null)loadFlatIndex();
    }

    private static ThreadFactory daemon(String name) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + " #" + n.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        };
    }

    // ------------------------------------------------------------------------------------------------
    // Static facade used by hooks
    // ------------------------------------------------------------------------------------------------

    public static LodManager get() {
        return instance;
    }
    static boolean allowsSyntheticDecoration(){return instance==null||instance.decorateSamples;}

    public static void onSettingsChanged() {
        if(instance!=null){instance.lastSelectMs=0;instance.maskRevision=Long.MIN_VALUE;instance.splitTiles.clear();}
    }

    public static boolean isActive() {
        return instance != null && Config.lodEnabled;
    }
    /** Full-detail terrain is wholly outside its clipping plane at this altitude. */
    public static boolean nativeBeyondView(){
        LodManager m=instance;
        return m!=null && Config.lodEnabled && m.gpuReady && m.altitudeGap()>m.realFar*1.25;
    }

    /** Called when the player's world changes (null = left the world). Client thread. */
    public static void onWorldChanged(World newWorld) {
        if (instance != null) {
            instance.shutdown();
            instance = null;
        }
        if (newWorld == null || !Config.lodEnabled || newWorld.provider == null || newWorld.provider.hasNoSky)
            return;
        Minecraft mc = Minecraft.getMinecraft();
        String key;
        File saveDir = null;
        boolean canGenerate = false;
        WorldInfo terrainInfo=newWorld.getWorldInfo();
        IntegratedServer server = mc.getIntegratedServer();
        if (server != null) {
            String folder = sanitize(server.getFolderName());
            key = "sp/" + folder;
            try {
                WorldServer ws = server.worldServerForDimension(newWorld.provider.dimensionId);
                if (ws != null) {
                    terrainInfo=ws.getWorldInfo();
                    // A world recreated under the same name must not show the old world's terrain.
                    key = "sp/" + folder + "-" + Long.toHexString(ws.getSeed());
                    // Keep caches of other worlds; no automatic filesystem deletion.
                }
                if (ws != null && ws.getSaveHandler() instanceof SaveHandler)
                    saveDir = ((SaveHandler) ws.getSaveHandler()).getWorldDirectory();
                canGenerate = ws != null;
            } catch (Throwable t) {
                t.printStackTrace();
            }
        } else {
            ServerData sd = mc.currentServerData;
            key = "mp/" + sanitize(sd != null && sd.serverIP != null ? sd.serverIP : "unknown");
        }
        File cache = Config.lodDiskCache
                ? new File(mc.mcDataDir, "neodymium-lod" + File.separator + key + File.separator + "DIM" + newWorld.provider.dimensionId)
                : null;
        instance = new LodManager(newWorld, cache, saveDir, canGenerate,terrainInfo);
    }

    private static String sanitize(String s) {return s.replaceAll("[^A-Za-z0-9._-]", "_");}
    public static void onFrameStart() {
        if (instance != null)
            instance.frameDrawn = false;
    }

    public static void onClientTickStatic() {
        LodManager m = instance;
        if (m != null && Config.lodEnabled) {
            long now=System.nanoTime();if(now-m.lastClientTick<50_000_000L)return;m.lastClientTick=now;
            long t0 = System.nanoTime();
            m.tick();
            m.statTickMicros = m.statTickMicros * 0.95 + (System.nanoTime() - t0) / 1000.0 * 0.05;
        }
    }

    /** A chunk on the client changed (received, or a section was rebuilt). */
    public static void markClientChunkDirty(int cx, int cz) {
        if (instance != null)
            instance.dirtyClientChunks.add(chunkKey(cx, cz));
    }

    public static void markClientChunkReceived(int cx, int cz) {
        // A full packet makes neighboring columns eligible for authoritative sampling too.
        for(int dz=-1;dz<=1;++dz)for(int dx=-1;dx<=1;++dx)markClientChunkDirty(cx+dx,cz+dz);
    }

    public static void markClientBlockDirty(int cx,int cz,int x,int y,int z,int oldId,int oldMeta,int id,int meta) {
        LodManager m=instance;if(m==null)return;
        if(!LodSampler.isSurface(oldId)&&!LodSampler.isSurface(id))return;
        // Leaf decay bookkeeping does not change its rendered species/texture.
        if(oldId==id && Block.blocksList[id] instanceof BlockLeaves && ((oldMeta^meta)&3)==0)return;
        short[] bottom=m.clientSurfaceBottom.get(chunkKey(cx,cz));
        if(bottom==null || y>=bottom[z<<4|x])markClientChunkDirty(cx,cz);
    }

    /** Whether a real (full detail) chunk mesh exists for this chunk column. */
    public static void setChunkMask(int cx, int cz, boolean hasMesh) {
        LodManager m = instance;
        if (m == null)
            return;
        int i = (cz & 255) << 8 | (cx & 255);
        byte v = (byte) (hasMesh ? 255 : 0); // R8 texture: 255 reads as 1.0 in the shader
        if (m.gpu.mask[i] != v) {
            m.gpu.mask[i] = v;
            m.gpu.maskDirty = true;
        }
    }

    /**
     * Whether (x, z) lies in a chunk without any block data, as seen by a chunk section being rebuilt:
     * missing, the empty placeholder, or created but not filled yet (no storage sections at all).
     */
    public static boolean isChunkWithoutData(IBlockAccess access, int x, int z) {
        if (!(access instanceof ChunkCache))
            return false;
        ChunkCache cc = (ChunkCache) access;
        int ix = (x >> 4) - cc.chunkX, iz = (z >> 4) - cc.chunkZ;
        Chunk[][] arr = cc.chunkArray;
        if (arr == null || ix < 0 || ix >= arr.length || iz < 0 || iz >= arr[ix].length)
            return false;
        Chunk c = arr[ix][iz];
        if (c == null || c.isEmpty())
            return true;
        for (ExtendedBlockStorage ebs : c.getBlockStorageArray())
            if (ebs != null)
                return false;
        return true;
    }

    /**
     * Whether all 8 neighbors of a chunk have block data on the client. Lighting at the edge of the loaded
     * area isn't settled (light can't come in from missing chunks), so the outer ring is left to the LOD.
     */
    public static boolean hasNeighborData(int cx, int cz) {
        World w = Minecraft.getMinecraft().theWorld;
        if (w == null)
            return true;
        LodManager m=instance;
        long key=chunkKey(cx,cz);
        if(m!=null) {
            if(m.neighborRevision!=LodHooks.clientDataRevision) {
                m.neighborData.clear();m.neighborRevision=LodHooks.clientDataRevision;
            }
            Boolean cached=m.neighborData.get(key);if(cached!=null)return cached;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0)
                    continue;
                Chunk c = w.getChunkFromChunkCoords(cx + dx, cz + dz);
                if (c == null || c.isEmpty() || LodHooks.version(c)==0 || !hasData(c)) {
                    if(m!=null)m.neighborData.put(key,false);
                    return false;
                }
            }
        }
        if(m!=null)m.neighborData.put(key,true);
        return true;
    }

    private static boolean hasData(Chunk c) {
        for (ExtendedBlockStorage ebs : c.getBlockStorageArray())
            if (ebs != null)
                return true;
        return false;
    }

    private int maskCount() {
        int n = 0;
        for (byte b : gpu.mask)
            if (b != 0)
                n++;
        return n;
    }

    private final byte[] frameMask = new byte[256 * 256];
    private int statMaskFull, statMaskPartial;

    /** Called before the real chunks to draw this frame are collected. */
    public static void beginFrameMask() {
        LodManager m = instance;
        if (m != null)
            Arrays.fill(m.frameMask, (byte) 0);
    }

    /** A real chunk is drawn this frame: the LOD terrain under it is hidden. */
    public static void markRealChunkDrawn(int cx, int cz, boolean complete) {
        LodManager m = instance;
        if (m == null)
            return;
        int i = (cz & 255) << 8 | (cx & 255);
        if (complete)
            m.frameMask[i] = (byte) 255;
        else if (m.frameMask[i] == 0)
            m.frameMask[i] = 1; // drawn, but not all sections built yet (debug count only)
    }

    /** Makes the mask exactly the real chunks drawn this frame (uploaded only if it changed). */
    public static void endFrameMask() {
        LodManager m = instance;
        if (m == null)
            return;
        int full = 0, partial = 0;
        for (int i = 0; i < m.frameMask.length; i++) {
            byte v = m.frameMask[i];
            if (v == (byte) 255)
                full++;
            else if (v == 1) {
                partial++;
                m.frameMask[i] = 0;
            }
        }
        m.statMaskFull = full;
        m.statMaskPartial = partial;
        if (!Arrays.equals(m.frameMask, m.gpu.mask)) {
            System.arraycopy(m.frameMask, 0, m.gpu.mask, 0, m.frameMask.length);
            m.gpu.maskDirty = true;
        }
    }

    public static void clearMask() {
        LodManager m = instance;
        if (m != null) {
            Arrays.fill(m.gpu.mask, (byte) 0);
            m.gpu.maskDirty = true;
        }
    }

    private boolean masked(int cx, int cz) {
        int camCx = (int) Math.floor(camX) >> 4, camCz = (int) Math.floor(camZ) >> 4;
        if (Math.max(Math.abs(cx - camCx), Math.abs(cz - camCz)) >= 120)
            return false;
        return gpu.mask[(cz & 255) << 8 | (cx & 255)] != 0;
    }

    /**
     * Called at the end of EntityRenderer.setupFog. Pushes normal distance fog out to the LOD distance
     * (only as far as LOD terrain actually has data), leaving special fogs (water, lava, blindness, void,
     * sky) alone.
     */
    public static void adjustFog(int fogType, float farPlaneDistance) {
        LodManager m = instance;
        if (m == null || !Config.lodEnabled || fogType < 0 || m.fogEnd <= 0)
            return;
        if (GL11.glGetInteger(GL11.GL_FOG_MODE) != GL11.GL_LINEAR)
            return;
        float end = GL11.glGetFloat(GL11.GL_FOG_END);
        if (end < farPlaneDistance * 0.9f || m.fogEnd <= end)
            return;
        // Start the fog early (vanilla uses 25% of the far plane) for some atmospheric perspective.
        GL11.glFogf(GL11.GL_FOG_START, m.fogEnd * 0.3f);
        GL11.glFogf(GL11.GL_FOG_END, m.fogEnd);
    }

    // ------------------------------------------------------------------------------------------------
    // Data flow
    // ------------------------------------------------------------------------------------------------

    /** Hands a finished sample (or null = unavailable) from any thread to the client thread. */
    void offerSample(LodSample s, long chunkKey, int sampleEpoch) {
        if (sampleEpoch != epoch)
            return;
        mainQueue.add(() -> {
            if(generationLevel(chunkKeyX(chunkKey),chunkKeyZ(chunkKey))<0){requested.remove(chunkKey);return;}
            flatPending.remove(chunkKey);
            if (s != null) {
                requested.remove(chunkKey);
                applySample(s);
            } else {
                requested.put(chunkKey, -(System.currentTimeMillis() + 600_000));
            }
        });
    }
    void cancelSample(long key,int sampleEpoch){if(sampleEpoch==epoch)mainQueue.add(()->requested.remove(key));}

    private int flatBaseHeight(){
        return flatProfile==null?-1:flatProfile.sample.height[0];
    }

    private void captureClientSample(Chunk chunk){
        applySample(LodSampler.sample(chunk,LodSample.SOURCE_CLIENT,flatBaseHeight()));
    }

    private void applySample(LodSample s) {
        long key=chunkKey(s.chunkX,s.chunkZ);
        // An older asynchronous request must not undo a live block update.
        if(s.source!=LodSample.SOURCE_CLIENT && clientSamples.contains(key))return;
        if(s.source==LodSample.SOURCE_CLIENT)clientSamples.add(key);
        if(flatProfile!=null){
            if(flatProfile.differs(s)){
                flatOverrides.add(key);markFlatDetail(s.chunkX,s.chunkZ);
                for(short h:s.height)flatHighestSurface=Math.max(flatHighestSurface,h);
                for(long surface:s.detached)flatHighestSurface=Math.max(flatHighestSurface,DetachedSurface.top(surface));
            }else if(!flatOverrides.remove(key)){
                // The preset already supplies this chunk at every level.
                return;
            }
        }
        if(s.source==LodSample.SOURCE_CLIENT) {
            short[] bottom=new short[256];
            for(int i=0;i<256;++i)bottom[i]=(short)Math.max(0,Math.min(s.groundHeight[i],s.height[i]-(s.depth[i]&255))-4);
            clientSurfaceBottom.put(key,bottom);
        }
        if (!LodColors.isReady())
            LodColors.ensureBuilt();
        int[] colors = new int[256], aux = new int[256], groundColor = new int[256];
        short[] top = new short[256], side = new short[256], groundHeight = new short[256];
        for (int i = 0; i < 256; i++) {
            if (s.height[i] <= 0)
                continue;
            int biome = s.biome[i] & 255;
            int id = s.block[i], meta = s.meta[i] & 15;
            top[i] = (short) (id << 4 | meta);
            side[i] = (short) (s.sideBlock[i] << 4 | (s.sideMeta[i] & 15));
            groundHeight[i] = s.groundHeight[i];
            groundColor[i] = s.groundHeight[i] < s.height[i]
                    ? LodColors.topColor(s.groundBlock[i], s.groundMeta[i] & 15, biome) : 0;
            if (s.depth[i] > 0) {
                side[i]=(short)((s.floorBlock[i]&65535)<<4 | (s.floorMeta[i]&15));
                // Store surface and floor separately. The shader uses the actual dynamic
                // lightmap (including gamma/night vision) and the texture's per-texel alpha.
                colors[i] = LodColors.topColor(id,meta,biome);
                int floor = LodColors.topColor(s.floorBlock[i], s.floorMeta[i] & 15, biome);
                int light = Math.max(0,15-3*(s.depth[i]&255));
                aux[i] = (floor&0xFFFFFF) | (light*17)<<24;
            } else {
                colors[i] = LodColors.topColor(id, meta, biome);
                if (LodSampler.isTree(id) || LodSampler.isTree(s.sideBlock[i])) {
                    // Real tree crowns look a little less saturated from afar (trunks, shadows, holes).
                    colors[i] = LodColors.desaturate(colors[i], 0.12f);
                }
                boolean snowyGrass = Block.snow != null && id == Block.snow.blockID && Block.blocksList[s.sideBlock[i]] instanceof BlockGrass;
                aux[i] = snowyGrass ? LodColors.snowySideColor() : LodColors.sideColor(s.sideBlock[i], s.sideMeta[i] & 15, biome);
                if (LodSampler.isTree(s.sideBlock[i]))
                    aux[i] = LodColors.desaturate(aux[i], 0.12f);
            }
        }
        int minLevel = 0;
        if (s.source != LodSample.SOURCE_CLIENT && flatProfile==null) {
            // Far-away samples only matter for the coarse levels displayed there.
            // Forced handoff bands can be finer than the distance-only rule,
            // particularly on Low. Populate the actual selected leaf or it will
            // request the same chunk forever without ever becoming complete.
            minLevel = Math.max(0,generationLevel(s.chunkX,s.chunkZ)-1);
        }
        minLevel=Math.max(minLevel,s.minLevel);
        store.applySample(s, colors, aux, top, side, groundHeight, groundColor, minLevel, System.currentTimeMillis());
        statSamplesApplied++;
    }

    /** The tile level that the selection shows at the given distance. */
    private static int displayLevel(double d) {
        int k = Math.max(1, Config.lodQuality);
        int level = 0;
        while (level < MAX_LEVEL && d >= (double) k * (1 << (level + 1)))
            level++;
        return level;
    }

    private void loadRegion(LodStore.Region r) {
        if (cacheDir == null || flatProfile!=null) {
            r.state = LodStore.REGION_LOADED;
            return;
        }
        File dir = cacheDir;
        submitIO(0, () -> {
            List<LodRegionIO.TileData> data;
            try {
                data = LodRegionIO.read(dir, r.level, r.rx, r.rz);
            } catch (Exception e) {
                System.out.println("[Neodymium LOD] Failed to read " + LodRegionIO.fileFor(dir, r.level, r.rx, r.rz) + ": " + e);
                data = Collections.emptyList();
            }
            List<LodRegionIO.TileData> result = data;
            mainQueue.add(() -> {
                if (store.regions.get(r.key) == r)
                    store.mergeLoaded(r, result, System.currentTimeMillis());
            });
        });
    }

    private void saveRegion(LodStore.Region r) {
        if (flatProfile!=null || cacheDir == null || r.state != LodStore.REGION_LOADED || !r.dirty)
            return;
        r.dirty = false;
        List<LodRegionIO.TileData> snapshot = new ArrayList<>(r.tiles.size());
        for (LodTile t : r.tiles)
            if (t.known > 0)
                snapshot.add(LodRegionIO.TileData.copyOf(t));
        File dir = cacheDir;
        submitIO(1, () -> {
            try {
                LodRegionIO.write(dir, r.level, r.rx, r.rz, snapshot);
            } catch (Exception e) {
                System.out.println("[Neodymium LOD] Failed to write region: " + e);
            }
        });
    }

    private void requestChunk(int cx, int cz, long priority) {
        long key = chunkKey(cx, cz);
        requested.put(key, System.currentTimeMillis());
        if (saveDir == null) {
            // Multiplayer: we only know what the client has seen.
            requested.put(key, -(System.currentTimeMillis() + 600_000));
            return;
        }
        ioOutstanding.incrementAndGet();
        File dir = saveDir;
        int myEpoch = epoch;
        boolean gen = flatProfile==null && canGenerate && Config.lodGenerate;
        submitIO(10 + priority, () -> {
            try {
                LodSample s = readSavedChunk(dir, cx, cz);
                if (s != null) {
                    offerSample(s, key, myEpoch);
                } else if (gen) {
                    LodGenerator.enqueue(key, myEpoch);
                } else {
                    offerSample(null, key, myEpoch);
                }
            } catch (Throwable t) {
                offerSample(null, key, myEpoch);
            } finally {
                ioOutstanding.decrementAndGet();
            }
        });
    }

    private LodSample readSavedChunk(File saveDir, int cx, int cz) throws Exception {
        NBTTagCompound level=readSavedLevel(saveDir,cx,cz);
        if(level==null || !level.hasKey("Sections"))return null;
        LodSample s=LodSampler.sampleNBT(level,cx,cz,LodSample.SOURCE_DISK,flatBaseHeight());
        if(!decorateSamples)return s;
        int missing=0;
        for(int z=0;z<2;++z)for(int x=0;x<2;++x) {
            NBTTagCompound origin=(x==1&&z==1)?level:readSavedLevel(saveDir,cx+x-1,cz+z-1);
            if(origin==null || !origin.getBoolean("TerrainPopulated"))missing|=1<<(z*2+x);
        }
        if(missing!=0)LodDecorator.decorate(s,missing);
        return s;
    }

    private static NBTTagCompound readSavedLevel(File saveDir, int cx, int cz) throws Exception {
        // Don't let RegionFileCache create empty region files for regions that don't exist yet.
        File region = new File(saveDir, "region" + File.separator + "r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
        if (!region.isFile())
            return null;
        DataInputStream in = RegionFileCache.getChunkInputStream(saveDir, cx, cz);
        if (in == null)
            return null;
        try {
            NBTTagCompound root = CompressedStreamTools.read(in);
            if (root == null || !root.hasKey("Level"))
                return null;
            return root.getCompoundTag("Level");
        } finally {
            in.close();
        }
    }

    private void submitIO(long priority, Runnable r) {
        ioExec.execute(new PTask(priority, seq.incrementAndGet(), r));
    }

    private void markFlatDetail(int cx,int cz){
        boolean changed=false;
        for(int level=0;level<=MAX_LEVEL;++level)changed|=flatDetailTiles.add(tileKey(level,cx>>level,cz>>level));
        if(changed)lastSelectMs=0;
    }
    private void loadFlatIndex(){
        if(saveDir==null){flatIndexReady=true;return;}
        submitIO(0,()->{
            File[] regions=new File(saveDir,"region").listFiles((dir,name)->name.endsWith(".mca"));
            if(regions!=null)for(File region:regions){
                try{
                    List<Long> keys=FlatLodProfile.savedChunks(region);
                    mainQueue.add(()->{flatSaved.addAll(keys);flatPending.addAll(keys);});
                }catch(IOException e){System.err.println("[Neodymium LOD] Flat region index unavailable: "+region.getName());}
            }
            mainQueue.add(()->{flatIndexReady=true;lastSelectMs=0;});
        });
    }

    private static final class PTask implements Runnable, Comparable<PTask> {
        final long priority, seq;
        final Runnable r;

        PTask(long priority, long seq, Runnable r) {
            this.priority = priority;
            this.seq = seq;
            this.r = r;
        }

        @Override
        public void run() {
            r.run();
        }

        @Override
        public int compareTo(PTask o) {
            int c = Long.compare(priority, o.priority);
            return c != 0 ? c : Long.compare(seq, o.seq);
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Client tick: apply results, select tiles, request data and meshes
    // ------------------------------------------------------------------------------------------------

    private void tick() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld != world || mc.renderViewEntity == null)
            return;
        camX = mc.renderViewEntity.posX;
        camY = mc.renderViewEntity.posY;
        camZ = mc.renderViewEntity.posZ;
        generationCenterX=(int)Math.floor(camX/16);generationCenterZ=(int)Math.floor(camZ/16);
        long now = System.currentTimeMillis();

        long deadline = System.nanoTime() + 4_000_000L;
        Runnable r;
        while (System.nanoTime() < deadline && (r = mainQueue.poll()) != null)
            r.run();

        processDirtyClientChunks(System.nanoTime() + 2_000_000L);

        generationHeight=altitudeGap();
        boolean moved = Double.isNaN(lastSelectX) || Math.abs(camX - lastSelectX) > 24 || Math.abs(camZ - lastSelectZ) > 24;
        if (moved || now - lastSelectMs > SELECT_INTERVAL_MS) {
            updateAnchor();
            select(now);
            lastSelectMs = now;
            lastSelectX = camX;
            lastSelectZ = camZ;
        }
        requestData(now);
        requestMeshes(now);

        if (now - lastEvictMs > 2000) {
            evict(now);
            if(gpuReady)gpu.maintain(now);
            lastEvictMs = now;
        }
        if (now - lastSaveMs > SAVE_INTERVAL_MS) {
            for (LodStore.Region reg : store.regions.values())
                saveRegion(reg);
            lastSaveMs = now;
        }
    }

    private void processDirtyClientChunks(long deadline) {
        if (dirtyClientChunks.isEmpty())
            return;
        Iterator<Long> it = dirtyClientChunks.iterator();
        while (it.hasNext() && System.nanoTime() < deadline) {
            long key = it.next();
            it.remove();
            int cx = chunkKeyX(key), cz = chunkKeyZ(key);
            Chunk c = world.getChunkFromChunkCoords(cx, cz);
            // Sampling the packet's own blocks needs no neighbor lighting. Do
            // this on the outer ring too, before native handoff becomes possible.
            if (c == null || c.isEmpty() || LodHooks.version(c)==0)
                continue;
            captureClientSample(c);
            ++clientRefreshes;
            requested.remove(key);
        }
    }

    private void updateAnchor() {
        int ax = (int) Math.floor(camX / 8192.0) * 8192;
        int az = (int) Math.floor(camZ / 8192.0) * 8192;
        if (Math.abs(ax - anchorX) > 16384 || Math.abs(az - anchorZ) > 16384 || (fogEnd < 0 && (ax != anchorX || az != anchorZ))) {
            anchorX = ax;
            anchorZ = az;
            // Meshes are relative to the anchor: rebuild everything.
            for (LodTile t : store.tiles.values()) {
                if (gpuReady)
                    gpu.release(t);
                t.meshedVersion = -1;
            }
        }
    }

    private void select(long now) {
        leaves.clear();
        selectionQuality=Config.lodQuality*distanceDetailScale();
        double q=Math.max(0,Math.min(1,(Config.lodQuality-32)/480d));
        nearOne=288+224*q;nearTwo=nearOne+96+160*q;nearFour=nearTwo+128+128*q;
        selectionFarQuality=Config.lodQuality<=128?selectionQuality:
                Math.max(128*distanceDetailScale(),Math.min(selectionQuality,128+Math.sqrt(Math.max(0,selectionQuality-128))*8));
        Arrays.fill(statLeavesPerLevel, 0);
        double maxDist = Config.lodDistance * 16.0;
        int top = MAX_LEVEL;
        int size = tileSizeBlocks(top);
        int minTx = (int) Math.floor((camX - maxDist) / size), maxTx = (int) Math.floor((camX + maxDist) / size);
        int minTz = (int) Math.floor((camZ - maxDist) / size), maxTz = (int) Math.floor((camZ + maxDist) / size);
        for (int tx = minTx; tx <= maxTx; tx++)
            for (int tz = minTz; tz <= maxTz; tz++)
                visit(top, tx, tz, maxDist, now);
        leaves.sort(Comparator.comparingDouble(this::tileDistance));
        Set<Long> selected=new HashSet<>();for(LodTile t:leaves)selected.add(t.key);
        if(!selected.equals(generationLeaves)){
            if(!generationLeaves.isEmpty()){
                for(long k:selected)if(!generationLeaves.contains(k)){double tileSpan=tileSizeBlocks(keyLevel(k));selectionChangedArea+=tileSpan*tileSpan;}
                for(long k:generationLeaves)if(!selected.contains(k)){double tileSpan=tileSizeBlocks(keyLevel(k));selectionChangedArea+=tileSpan*tileSpan;}
            }
            ++selectionRevisions;
        }
        generationLeaves=selected;
        if(flatProfile!=null){
            flatRequests.clear();
            for(long key:flatPending)if(generationLevel(chunkKeyX(key),chunkKeyZ(key))>=0)flatRequests.add(key);
            flatRequests.sort(Comparator.comparingDouble(k->Math.hypot(chunkKeyX(k)*16d+8-camX,chunkKeyZ(k)*16d+8-camZ)));
        }

        // What to draw, and how far out the LOD terrain has no holes (the fog follows that).
        drawTiles.clear();
        holeDist = maxDist;
        for (int tx = minTx; tx <= maxTx; tx++)
            for (int tz = minTz; tz <= maxTz; tz++)
                drawSelect(top, tx, tz, maxDist, now, false);
        coverage = (float) holeDist;
        drawTileKeys.clear();
        for(LodTile t:drawTiles)drawTileKeys.add(t.key);
        maskRevision=Long.MIN_VALUE;
        splitTiles.removeIf(k->distToSquare(camX,camZ,(double)keyX(k)*tileSizeBlocks(keyLevel(k)),
                (double)keyZ(k)*tileSizeBlocks(keyLevel(k)),tileSizeBlocks(keyLevel(k)))>maxDist);
        clientSamples.removeIf(k->Math.abs((long)chunkKeyX(k)*16-camX)>maxDist+512
                ||Math.abs((long)chunkKeyZ(k)*16-camZ)>maxDist+512);
        clientSurfaceBottom.keySet().retainAll(clientSamples);
    }

    private double holeDist;

    /** A tile can be drawn: it has a mesh of mostly exact data (or real chunks cover it). */
    private static boolean ready(LodTile t) {
        if (t == null)
            return false;
        if (t.covered)
            return true;
        return t.hasMesh() && t.meshedVersion >= 0 && t.meshGood;
    }

    private void touch(LodTile t, long now) {
        t.lastUsedMs = now;
        LodStore.Region r = store.regions.get(regionKeyOf(t.level, t.tx, t.tz));
        if (r != null)
            r.lastUsedMs = now;
    }

    /**
     * Mirrors {@link #visit}: adds what to draw for this subtree to {@link #drawTiles}. Returns whether the
     * subtree is fully drawn. A leaf that isn't ready falls back to its children (if they are), a subtree
     * that isn't complete to this tile (if it is ready). Holes are only counted where no ancestor can stand in.
     */
    private boolean drawSelect(int level, int tx, int tz, double maxDist, long now, boolean ancestorReady) {
        int size = tileSizeBlocks(level);
        double d = distToSquare(camX, camZ, (double) tx * size, (double) tz * size, size);
        if (d > maxDist)
            return true;
        LodTile t = store.tiles.get(tileKey(level, tx, tz));
        if (t != null)
            t.covered = !useFlatOverheadLod() && level <= 3 && t.waterCells == 0 && withinRealFar(t) && fullyMasked(t);
        boolean selfReady = ready(t);
        boolean split = shouldSplit(level,tx,tz,d);
        if (!split) {
            if (selfReady) {
                add(t);
                return true;
            }
            // Not built yet: the finer tiles may still be there (when moving away).
            if (level > 0) {
                LodTile[] kids = new LodTile[4];
                boolean all = true;
                for (int k = 0; k < 4; k++) {
                    kids[k] = store.tiles.get(tileKey(level - 1, tx * 2 + (k & 1), tz * 2 + (k >> 1)));
                    all &= ready(kids[k]);
                }
                if (all) {
                    for (LodTile c : kids) {
                        touch(c, now);
                        add(c);
                    }
                    return true;
                }
            }
            if (!ancestorReady) {
                // Nothing better to show: whatever mesh there is (e.g. of provisional data).
                if (t != null && t.hasMesh() && t.meshedVersion >= 0) {
                    add(t);
                    if (t.known < CELL_COUNT / 2)
                        holeDist = Math.min(holeDist, d);
                } else {
                    holeDist = Math.min(holeDist, d);
                }
            }
            return false;
        }
        int mark = drawTiles.size();
        boolean all = true;
        for (int a = 0; a < 2; a++)
            for (int b = 0; b < 2; b++)
                all &= drawSelect(level - 1, tx * 2 + a, tz * 2 + b, maxDist, now, ancestorReady || selfReady);
        if (all)
            return true;
        if (selfReady) {
            // Some finer tile isn't ready: show this one until all are.
            while (drawTiles.size() > mark)
                drawTiles.remove(drawTiles.size() - 1);
            touch(t, now);
            add(t);
            return true;
        }
        return false;
    }

    private void add(LodTile t) {
        if (!t.covered && t.gpuVertexCount > 0)
            drawTiles.add(t);
    }

    private void visit(int level, int tx, int tz, double maxDist, long now) {
        int size = tileSizeBlocks(level);
        double d = distToSquare(camX, camZ, (double) tx * size, (double) tz * size, size);
        if (d > maxDist)
            return;
        if (shouldSplit(level,tx,tz,d)) {
            for (int a = 0; a < 2; a++)
                for (int b = 0; b < 2; b++)
                    visit(level - 1, tx * 2 + a, tz * 2 + b, maxDist, now);
            return;
        }
        LodTile t = store.getOrCreate(level, tx, tz, now);
        if(flatProfile!=null)flatProfile.seed(t);
        else if (t.known < CELL_COUNT)
            store.seedFromParent(t, now);
        LodStore.Region r = store.regions.get(regionKeyOf(level, tx, tz));
        if (r != null)
            r.lastUsedMs = now;
        // Tiles entirely under drawn real chunks are skipped.
        t.covered = !useFlatOverheadLod() && level <= 3 && t.waterCells == 0 && withinRealFar(t) && fullyMasked(t);
        leaves.add(t);
        statLeavesPerLevel[level]++;
    }

    private boolean fullyMasked(LodTile t) {
        int n = 1 << t.level;
        int cx0 = t.tx << t.level, cz0 = t.tz << t.level;
        for (int a = 0; a < n; a++)
            for (int b = 0; b < n; b++)
                if (!masked(cx0 + a, cz0 + b))
                    return false;
        return true;
    }

    private boolean shouldSplit(int level,int tx,int tz,double distance) {
        if(level==0)return false;
        int size=tileSizeBlocks(level);
        double dx=Math.max(0,Math.max(tx*(double)size-camX,camX-(tx+1d)*size));
        double dz=Math.max(0,Math.max(tz*(double)size-camZ,camZ-(tz+1d)*size));
        double edge=Math.max(dx,dz);
        // Quality buys nearby geometry first. Separate one-, two- and four-block
        // stages keep the first reduction away from the native handoff.
        double vertical=altitudeGap();
        double bandDistance=Math.hypot(edge,vertical);
        long key=tileKey(level,tx,tz);
        boolean flatDetail=flatProfile!=null && flatDetailTiles.contains(key);
        if(flatProfile!=null){
            // A uniform tile is already exact. Its texture and native mask
            // are evaluated in world space, regardless of the tile size.
            if(!flatDetail)return false;
            // Spend detail on real features, where the ordinary median can
            // average an entire roof into the plain.
            if(level>FlatLodProfile.MAX_DETAIL_LEVEL)return true;
        }
        boolean near=bandDistance<nearOne || level>1&&bandDistance<nearTwo || level>2&&bandDistance<nearFour;
        // A dead band retains the selected level under small camera movements. Height is
        // measured against a stable world envelope, not a changing provisional mesh.
        // Higher presets extend fine cells, rather than multiplying every far
        // threshold by the same large factor. Distant quality still progresses.
        double detail=flatDetail?Math.max(selectionFarQuality,selectionQuality*2):selectionFarQuality;
        double threshold=detail*(1<<level)*(splitTiles.contains(key)?1.10:1.0);
        boolean split=near || Math.hypot(distance,vertical)<threshold;
        if(split)splitTiles.add(key);else splitTiles.remove(key);
        return split;
    }
    private double altitudeGap(){return Math.max(0,Math.max(camY-256,-camY));}
    private boolean useFlatOverheadLod(){
        // At this height native nearest-filtered grass becomes a noisy square.
        // Only replace it where a drawable LOD mesh covers the column.
        return flatProfile!=null && camY>3072;
    }
    /** Spend a smaller distance budget on finer cells, without reducing the
     * established 2048+ quality or changing the altitude-aware distance metric. */
    private static double distanceDetailScale(){return Math.max(1,Math.min(2,Math.sqrt(2048d/(Config.lodDistance*16d))));}

    /** Whether all of the tile is nearer than the real far clipping plane (so real chunks there are visible). */
    private boolean withinRealFar(LodTile t) {
        int size = tileSizeBlocks(t.level);
        double x0 = (double) t.tx * size, z0 = (double) t.tz * size;
        double dx = Math.max(Math.abs(camX - x0), Math.abs(camX - (x0 + size)));
        double dz = Math.max(Math.abs(camZ - z0), Math.abs(camZ - (z0 + size)));
        double dy = Math.max(camY, 256 - camY);
        return dx * dx + dz * dz + dy * dy < (double) realFar * realFar;
    }

    private double tileDistance(LodTile t) {
        int size = tileSizeBlocks(t.level);
        return distToSquare(camX, camZ, (double) t.tx * size, (double) t.tz * size, size);
    }

    /**
     * Requests missing samples in passes: first one sample per tile, then a 2x2 grid, 4x4, ... (see
     * {@link LodStore#strideOf}). Within a pass, nearer tiles go first. Since tiles get bigger with
     * distance, this roughly orders requests by on-screen error: the whole view fills in coarsely within
     * seconds and is then refined.
     */
    private void requestData(long now) {
        if(mainQueue.size()>512)return; // bound CPU-sample backlog as well as generation/I/O
        requested.values().removeIf(v -> v >= 0 ? now - v > 60_000 : now > -v);
        if(flatProfile!=null){
            int slots=MAX_IO_OUTSTANDING-ioOutstanding.get();
            Iterator<Long> it=flatRequests.iterator();
            while(it.hasNext()){
                long key=it.next();
                if(clientSamples.contains(key)||!flatPending.contains(key)){flatPending.remove(key);it.remove();continue;}
                if(slots<=0)break;
                if(!requested.containsKey(key)){requestChunk(chunkKeyX(key),chunkKeyZ(key),0);--slots;}
            }
            return;
        }

        int[] budget = {MAX_IO_OUTSTANDING - ioOutstanding.get(), 64};
        boolean genFull = LodGenerator.queued.get() >= MAX_GEN_OUTSTANDING;
        // Complete nearby columns first, reserving at least a quarter of each
        // refill for the original progressive background pass. A large far world
        // cannot starve the first view, nor can a busy near band starve the horizon.
        int reserve=(budget[0]+3)/4;
        requestDataPasses(now,budget,genFull,true,reserve);
        requestDataPasses(now,budget,genFull,false,0);
    }

    private void requestDataPasses(long now,int[] budget,boolean genFull,boolean near,int reserve){
        double nearRadius=Math.min(384,Config.lodDistance*8d);
        for (int pass = 0; pass <= 4; pass++) {
            for (LodTile t : leaves) {
                // Native packets already enqueue authoritative client snapshots. Do not
                // scan millions of unavailable grid cells after the I/O budget is spent.
                if (budget[0] <= reserve || genFull)
                    return;
                double dist=tileDistance(t);
                if(near && dist>nearRadius)break; // leaves already sorted once per selection
                if (t.covered || t.isCompleteFor())
                    continue;
                LodStore.Region r = store.regions.get(regionKeyOf(t.level, t.tx, t.tz));
                if (r == null || r.state != LodStore.REGION_LOADED)
                    continue; // wait for the disk cache first
                int level = t.level;
                int grid = level <= 4 ? 1 << level : CELLS;
                if (pass > Integer.numberOfTrailingZeros(grid))
                    continue;
                int stride = grid >> pass;
                for (int b = 0; b < grid; b += stride) {
                    for (int a = 0; a < grid; a += stride) {
                        if (pass > 0 && a % (stride * 2) == 0 && b % (stride * 2) == 0)
                            continue; // belongs to an earlier pass
                        int cx, cz;
                        if (level <= 4) {
                            int n = 16 >> level;
                            if (!cellsInexact(t, a * n, b * n, n))
                                continue;
                            cx = (t.tx << level) + a;
                            cz = (t.tz << level) + b;
                        } else {
                            if ((t.flags[b * CELLS + a] & LodTile.CENTER) != 0)
                                continue;
                            int sub = level - 4;
                            int half = 1 << (sub - 1);
                            cx = (((t.tx << 4) + a) << sub) + half;
                            cz = (((t.tz << 4) + b) << sub) + half;
                        }
                        int before=budget[0];
                        request(cx, cz, (near?0:5_000_000L)+pass*1_000_000L+(long)dist, budget, genFull);
                        if(before!=budget[0]){if(near)++nearPriorityRequests;else ++backgroundRequests;}
                        if(budget[0]<=reserve)return;
                    }
                }
            }
        }
    }

    private void request(int cx, int cz, long priority, int[] budget, boolean genFull) {
        long key = chunkKey(cx, cz);
        if (requested.containsKey(key))
            return;
        if (budget[1] > 0) {
            Chunk c = world.getChunkFromChunkCoords(cx, cz);
            if (c != null && !c.isEmpty() && LodHooks.version(c)!=0) {
                captureClientSample(c);
                budget[1]--;
                return;
            }
        }
        if (budget[0] <= 0 || genFull)
            return;
        requestChunk(cx, cz, priority);
        budget[0]--;
    }

    /** Whether any cell in the block lacks exact data. */
    private static boolean cellsInexact(LodTile t, int i0, int j0, int n) {
        for (int j = j0; j < j0 + n; j++)
            for (int i = i0; i < i0 + n; i++)
                if ((t.flags[j * CELLS + i] & LodTile.CENTER) == 0)
                    return true;
        return false;
    }

    private void requestMeshes(long now) {
        if (!gpuReady)
            return;
        for (LodTile t : leaves) {
            if (meshOutstanding.get() >= MAX_MESH_OUTSTANDING)
                break;
            if (t.covered || t.known == 0 || t.meshPending || t.meshInputVersion == t.meshedVersion)
                continue;
            if (now - t.lastMeshBuildMs < MESH_REBUILD_MIN_MS)
                continue;
            LodStore.Region r = store.regions.get(regionKeyOf(t.level, t.tx, t.tz));
            if (r == null || r.state != LodStore.REGION_LOADED)
                continue;
            t.meshPending = true;
            t.lastMeshBuildMs = now;
            float[][] edges=LodMesher.gatherEdges(store,t);
            if(flatProfile!=null){
                float surface=flatProfile.surfaceHeight();
                for(float[] edge:edges)
                    for(int i=0;i<edge.length;++i)
                        if(edge[i]<0)edge[i]=surface;
            }
            LodMesher.Input in = new LodMesher.Input(store,t,edges,anchorX,anchorZ,gpu.indexed(),flatProfile!=null);
            meshOutstanding.incrementAndGet();
            meshExec.execute(new PTask((long) tileDistance(t), seq.incrementAndGet(), () -> {
                try {
                    meshResults.add(meshers.get().build(in));
                } catch (Throwable e) {
                    e.printStackTrace();
                    mainQueue.add(() -> { ++statMeshFailures; LodTile failed=store.tiles.get(in.key); if(failed==t)failed.meshPending=false; });
                } finally {
                    meshOutstanding.decrementAndGet();
                }
            }));
        }
    }

    private void processMeshResults() {
        long deadline = System.nanoTime() + 3_000_000L;
        int bytes = 0;
        LodMesher.Result res;
        while (bytes < 8 << 20 && System.nanoTime() < deadline && (res = meshResults.poll()) != null) {
            LodTile t = store.tiles.get(res.key);
            if (t == null)
                continue;
            t.meshPending = false;
            if (res.anchorX != anchorX || res.anchorZ != anchorZ) {
                t.meshedVersion = -1;
                continue;
            }
            if (gpu.upload(t, res)) {
                t.meshedVersion = res.version;
                t.meshGood = res.good;
                t.meshComplete = res.complete;
                bytes += res.data.length;
            }
        }
    }

    private void evict(long now) {
        List<LodStore.Region> old = new ArrayList<>();
        for (LodStore.Region r : store.regions.values()) {
            if (r.state != LodStore.REGION_LOADED)
                continue;
            long last = r.lastUsedMs;
            for (LodTile t : r.tiles)
                last = Math.max(last, t.lastUsedMs);
            r.lastUsedMs = last;
            if (now - last > REGION_EVICT_MS && !retainFlatDetails(r))
                old.add(r);
        }
        for (LodStore.Region r : old) {
            if(flatProfile!=null && r.level==0)for(LodTile t:r.tiles){
                long key=chunkKey(t.tx,t.tz);
                if(flatOverrides.contains(key)){
                    flatPending.add(key);
                    clientSamples.remove(key);
                }
            }
            saveRegion(r);
            store.removeRegion(r, t -> {
                if (gpuReady)
                    gpu.release(t);
            });
        }
    }

    private boolean retainFlatDetails(LodStore.Region region){
        if(flatProfile==null || region.level>FlatLodProfile.MAX_DETAIL_LEVEL)return false;
        double radius=Config.lodDistance*16.0;
        for(LodTile tile:region.tiles)
            if(flatDetailTiles.contains(tile.key) && tileDistance(tile)<=radius)return true;
        return false;
    }

    // ------------------------------------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------------------------------------

    /**
     * Draws LOD terrain. Called by the chunk renderer before it draws pass 0, with the game's
     * model-view (rotation only) and projection matrices and the eye position.
     */
    public static void render(FloatBuffer modelView, FloatBuffer gameProj, double eyeX, double eyeY, double eyeZ, float nativeYOffset) {
        LodManager m = instance;
        if (m == null || !Config.lodEnabled || m.frameDrawn)
            return;
        long t0 = System.nanoTime();
        m.renderImpl(modelView, gameProj, eyeX, eyeY, eyeZ,nativeYOffset);
        m.statRenderMicros = m.statRenderMicros * 0.95 + (System.nanoTime() - t0) / 1000.0 * 0.05;
    }

    private void renderImpl(FloatBuffer modelView, FloatBuffer gameProj, double eyeX, double eyeY, double eyeZ, float nativeYOffset) {
        if (frameDrawn)
            return;
        frameDrawn = true;
        if (!gpuReady) {
            if (gpuFailed)
                return;
            gpuReady = gpu.init();
            gpuFailed = !gpuReady;
            if (!gpuReady)
                return;
        }
        LodColors.ensureBuilt();
        if(highAltitude()){
            long deadline=System.nanoTime()+600_000L;Runnable work;
            while(System.nanoTime()<deadline && (work=mainQueue.poll())!=null)work.run();
        }
        processMeshResults();

        // Fog distance follows the LOD coverage, smoothly.
        float maxEnd = Config.lodDistance * 16f;
        float target = Math.min(maxEnd, coverage);
        long nowNanos = System.nanoTime();
        float dt = lastFogNanos == 0 ? 0f : Math.min(0.1f, (nowNanos - lastFogNanos) / 1e9f);
        lastFogNanos = nowNanos;
        if (fogEnd < 0) {
            fogEnd = target;
        } else if (target > fogEnd) {
            // Out: up to half the distance per second. In: slower, so short-lived gaps don't pump the fog.
            fogEnd = Math.min(target, fogEnd + Math.max(64f, fogEnd * 0.5f) * dt);
        } else {
            fogEnd = Math.max(target, fogEnd - Math.max(32f, fogEnd * 0.2f) * dt);
        }

        float near = 8f, far = (float)Math.hypot(maxEnd,altitudeGap()) * 1.3f + 256f;
        // The real terrain's far clipping plane: past it, real chunks are clipped away, so the LOD must
        // show there even where the mask says a real chunk exists.
        float m10 = gameProj.get(10), m14 = gameProj.get(14);
        realFar = Math.abs(m10 + 1f) > 1e-6f ? m14 / (m10 + 1f) : Float.MAX_VALUE;
        FloatBuffer proj = gpu.lodProjection(gameProj, near, far);

        mvMat.load(modelView);
        modelView.position(0);
        projMat.load(proj);
        proj.position(0);
        Matrix4f.mul(projMat, mvMat, mvpMat);
        frustum.extractPlanes(mvpMat);

        visible.clear();
        statDrawnVertices = 0;
        statFurthestVisible=0;
        for (LodTile t : drawTiles) {
            if (t.covered || t.gpuVertexCount <= 0)
                continue;
            int size = tileSizeBlocks(t.level);
            double x0 = (double) t.tx * size - eyeX, z0 = (double) t.tz * size - eyeZ;
            if (!frustum.testAABB(x0, t.meshMinY - eyeY, z0, x0 + size, t.meshMaxY - eyeY + nativeYOffset, z0 + size))
                continue;
            visible.add(t);
            statFurthestVisible=Math.max(statFurthestVisible,tileDistance(t));
            statDrawnVertices += t.gpuVertexCount;
        }
        statDrawnTiles = visible.size();

        fogColorBuf.clear();
        GL11.glGetFloat(GL11.GL_FOG_COLOR, fogColorBuf);
        for (int i = 0; i < 4; i++)
            fogColor[i] = fogColorBuf.get(i);
        float fogStart = GL11.glGetFloat(GL11.GL_FOG_START);
        float fogEndGl = GL11.glGetFloat(GL11.GL_FOG_END);
        int fogMode = GL11.glGetInteger(GL11.GL_FOG_MODE);
        float fogDensity = GL11.glGetFloat(GL11.GL_FOG_DENSITY);
        boolean fogOn = GL11.glIsEnabled(GL11.GL_FOG);

        int sky = 0xFFFFFF;
        try {
            int[] lm = Minecraft.getMinecraft().entityRenderer.lightmapColors;
            if (lm != null && lm.length > 240)
                sky = lm[240];
        } catch (Throwable ignored) {
        }

        int camCx = (int) Math.floor(eyeX) >> 4, camCz = (int) Math.floor(eyeZ) >> 4;
        if (DEBUG_NO_DRAW)
            return;
        gpu.draw(visible, modelView, proj, gameProj,
                (float) (anchorX - eyeX), (float) -eyeY, (float) (anchorZ - eyeZ),
                fogColor, fogStart, fogEndGl, fogMode, fogDensity, fogOn, sky,
                anchorX >> 4, anchorZ >> 4, camCx, camCz, realFar, flatProfile!=null, nativeYOffset-0.001f);
    }

    // ------------------------------------------------------------------------------------------------

    private void shutdown() {
        LodGenerator.reset(null, EPOCHS.incrementAndGet(), dimension);
        // Apply what already arrived, then save everything.
        Runnable r;
        while ((r = mainQueue.poll()) != null) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
        for (LodStore.Region reg : store.regions.values())
            saveRegion(reg);
        meshExec.shutdownNow();
        ioExec.shutdown();
        try {
            ioExec.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        if (gpuReady)
            gpu.destroy();
        gpuReady = false;
        store.clear(t -> {});
    }

    public static List<String> debugText() {
        LodManager m = instance;
        if (m == null)
            return Collections.emptyList();
        List<String> out = new ArrayList<>();
        StringBuilder lv = new StringBuilder();
        for (int l = 0; l <= MAX_LEVEL; l++)
            if (m.statLeavesPerLevel[l] > 0)
                lv.append(" L").append(l).append(':').append(m.statLeavesPerLevel[l]);
        out.add("LOD: " + m.statDrawnTiles + "/" + m.leaves.size() + " tiles, " + m.gpu.triangleCount(m.statDrawnVertices) / 1000 + "K tris, "
                + m.gpu.usedBytes() / 1024 / 1024 + "/" + m.gpu.capacityBytes() / 1024 / 1024 + "MB");
        out.add("LOD levels:" + lv + String.format(" | cost: render %.0fus cpu, tick %.0fus | real far %.0f | real chunks %d complete, %d partial",
                m.statRenderMicros, m.statTickMicros, m.realFar, m.statMaskFull, m.statMaskPartial));
        long gen = LodGenerator.generated.get();
        out.add("LOD data: " + m.store.tiles.size() + " tiles, " + m.store.regions.size() + " regions, samples " + m.statSamplesApplied
                + ", io " + m.ioOutstanding.get() + ", gen " + LodGenerator.queued.get() + " (" + gen + " done, "
                + (gen > 0 ? LodGenerator.generationNanos.get() / gen / 1000 : 0) + "us avg), mesh " + m.meshOutstanding.get()
                + ", fog " + (int) m.fogEnd + ", mask " + m.maskCount());
        return out;
    }
}

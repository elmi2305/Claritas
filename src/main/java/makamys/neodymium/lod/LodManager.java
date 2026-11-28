/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import makamys.neodymium.util.FrustumHelper;
import gnu.trove.iterator.TLongIterator;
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
    private long lastRefillMs,frameWorkNanos,nativeFrameWorkNanos;
    private long interFrameWorkLimit=Long.MAX_VALUE;
    private long speedupSlices;
    public static final long NATIVE_FRAME_BUDGET_NANOS=750_000L;
    private int progressivePass;
    private boolean meshInputsNeedWork=true;
    private long meshWakeRevision,meshScanRevision,meshScanRetryAt;
    private int meshScanCursor;
    private List<LodTile> meshScanLeaves;
    private double maxMeshRequestMicros;
    private void wakeMeshRequests(){meshInputsNeedWork=true;++meshWakeRevision;}
    private boolean selectionDirty=true,horizonNeedsRetry;
    private long selectionNativeChangesRetained,selectionPolicyCancellations,selectionProofWaitFrames;
    private boolean refinementFrontierPending;
    private int zoomDetailLimit=LodZoomViewTiers.FIRST_TIER,selectedZoomDetailLimit=LodZoomViewTiers.FIRST_TIER;
    private final LodZoomViewTiers zoomViewTiers = new LodZoomViewTiers();
    private long zoomViewRestarts, zoomViewRestores;
    private boolean recoveringZoomDirection;
    private boolean selectedZoomDetailCapped,selectedZoomed;
    private static final int MAX_PENDING_ZOOM_GROUPS = 16;
    private List<LodTile> zoomPromotionWork = List.of();
    private LodLongSet zoomPromotionParents = new LodLongSet();
    private boolean promoteFinalZoomGroups;
    private int visibleZoomGroups, pendingZoomGroups;
    private long zoomPromotionRequests;
    private double firstFinalZoomGroupSeconds = -1;
    private LodLongSet activeRegions=new LodLongSet();
    private SelectionBuild selectionBuild;
    private long selectionSlices;
    private long selectedTerrainRevision=Long.MIN_VALUE,selectionPasses;
    private long nativeOwnershipRevision,horizonPolicyRevision,nativeCoverageRevision,drawPromotionRevision;
    private long selectedOwnershipRevision,selectedHorizonPolicyRevision,selectedNativeCoverageRevision,selectedDrawPromotionRevision;
    private double maxSelectionMicros;
    private long nextMeshWorkMs;
    private int maskCameraX=Integer.MIN_VALUE,maskCameraZ;
    private boolean maskFlatOverhead;
    public static int pending() {
        LodManager m=instance;if(m==null)return Config.lodEnabled?1:0;
        if(m.gpuFailed)return Integer.MAX_VALUE;
        if(m.flatProfile!=null && !m.flatIndexReady)return 1;
        int n=m.ioOutstanding.get()+m.meshInFlight.get()+LodGenerator.queued.get()+LodGenerator.sparseOutstanding.get()+m.mainQueue.size()+m.dirtyClientChunks.size();
        n+=m.flatRequests.size();
        if(m.refinementFrontierPending)++n;
        if(m.selectionBuild!=null)++n;
        for(LodTile t:m.leaves)if(!t.covered&&(!t.isCompleteFor()||!t.hasMesh()||t.meshedVersion!=t.meshInputVersion))++n;
        return n;
    }

    /** Visual captures may retain a completed mesh while live block edits rebuild it.
     * Initial terrain and refinement still take priority. */
    public static boolean visualReady() {
        LodManager m=instance;if(m==null || m.hasUnpublishedDemand() || !m.gpuReady || m.gpuFailed || m.coverage<Config.lodDistance*16)return false;
        if(makamys.neodymium.Neodymium.isActive()&&makamys.neodymium.Neodymium.renderer.pendingGpuUploads()!=0&&!nativeBeyondView())return false;
        if(m.flatProfile!=null&&(!m.flatIndexReady||!m.flatRequests.isEmpty()))return false;
        for(LodTile t:m.leaves)if(!t.covered && (!t.isCompleteFor()||!t.hasMesh()||!t.meshGood||!t.meshComplete))return false;
        if(m.flatProfile!=null)for(LodTile t:m.leaves)
            if(!t.covered&&t.meshedVersion!=t.meshInputVersion)return false;
        return true;
    }
    /** Existing fully refined geometry remains ready during maintenance for the same demand.
     * Pose/lens, native ownership, newly required water meshes and lost occluders must publish first. */
    private boolean hasUnpublishedDemand(){
        return loadingCoverage||selectedLoadingCoverage!=loadingCoverage||refinementFrontierPending||zoomRefinementPending()
                ||lastSelectMs==0||selectedViewRevision!=view.revision()||camX!=lastSelectX||camY!=lastSelectY||camZ!=lastSelectZ
                ||nativeOwnershipRevision!=selectedOwnershipRevision||horizonPolicyRevision!=selectedHorizonPolicyRevision
                ||nativeCoverageRevision!=selectedNativeCoverageRevision||drawPromotionRevision!=selectedDrawPromotionRevision;
    }
    public static Map<String,Object> statistics() {
        Map<String,Object> s=new LinkedHashMap<>();LodManager m=instance;
        s.put("enabled",m!=null&&Config.lodEnabled);s.put("radiusBlocks",Config.lodDistance*16);
        s.put("readinessVersion","published-demand-v2");
        if(m!=null){s.put("loadingPreviewCandidates",m.loadingMeshTiles.size());s.put("loadingPreviewMeshRequests",m.loadingPreviewWork.size());}
        if(m!=null){s.put("refinementFrontierPending",m.refinementFrontierPending);s.put("gpuDeferredUploads",m.gpu.deferredUploads);}
        if(m!=null){s.put("gpuReclaimedMeshes",m.gpu.reclaimedMeshes);s.put("gpuReclaimedMeshBytes",m.gpu.reclaimedMeshBytes);}
        if(m!=null)s.put("gpuVertexBytes",m.gpu.vertexBytes());
        s.put("allocationPolicyVersion","paged-packed-retirement-v3");
        s.put("nativeMaskStorageVersion","reused-columns-v1");
        s.put("nativeSchedulingPolicy","shared-frame-quota-v2");
        s.put("loadingPriorityPolicy",LodLoadingPriority.POLICY);
        s.put("focusPriorityPolicy",LodView.FOCUS_VERSION);
        s.put("fallbackCoveragePolicy","bounded-retained-4x4-mesh-and-requested-detail-v7");
        s.put("nativeWaterFloorPolicy","physical-bed-translucency-v3");
        if(m!=null)s.put("partialParentDraws",m.gpu.partialParentDraws);
        s.put("horizonDetailMinQuality",64);s.put("horizonDetailBlendPixels",new int[]{2,8});
        if(m!=null){s.put("surfaceNearFirst",m.surfaceNearFirst());s.put("nearPriorityRadius",m.surfaceNearFirst()?2048:384);}
        if(m!=null){s.put("gpuPages",m.gpu.pageCount());s.put("gpuPageHeadroomDeferrals",m.gpu.pageHeadroomDeferrals);s.put("gpuPageMoves",m.gpu.pageMoves);s.put("gpuPageMoveBytes",m.gpu.pageMoveBytes);s.put("gpuPageMoveFailures",m.gpu.pageMoveFailures);s.put("gpuPagesReleased",m.gpu.pagesReleased);}
        if(m!=null){s.put("originGroupBuilds",m.gpu.originGroupBuilds);s.put("originGroupReuses",m.gpu.originGroupReuses);}
        if(m!=null){s.put("commandGroupBuilds",m.gpu.commandGroupBuilds);s.put("commandGroupReuses",m.gpu.commandGroupReuses);s.put("commandCacheBytes",m.gpu.commandCacheBytes());}
        if(m!=null){s.put("nativeClipNear",m.realNear);s.put("nativeClipFarLowerBound",m.realFar);}
        if(m!=null){s.put("completedMeshResultsPending",m.meshResults.size());s.put("meshPayloadReuses",m.meshPayloads.reuses());}
        if(m!=null){s.put("selectionNativeChangesRetained",m.selectionNativeChangesRetained);s.put("selectionPolicyCancellations",m.selectionPolicyCancellations);s.put("selectionProofWaitFrames",m.selectionProofWaitFrames);}
        if(m!=null){s.put("meshRequestMaxMicros",m.maxMeshRequestMicros);s.put("meshScanCursor",m.meshScanCursor);}
        if(m!=null){s.put("unpublishedDemand",m.hasUnpublishedDemand());s.put("backgroundSelectionPending",m.selectionBuild!=null&&!m.hasUnpublishedDemand());}
        if(m!=null){s.put("frameWorkBudgetMicros",LodLoading.frameBudget(FRAME_WORK_BUDGET_NANOS)/1000);s.put("rendererSpeedup",LodLoading.turbo());s.put("loadingSpeed",Config.lodLoadingSpeed);s.put("selectionSliced",SLICED_SELECTION);s.put("selectionBuildPending",m.selectionBuild!=null);s.put("selectionSlices",m.selectionSlices);s.put("selectionBuildPhase",m.selectionBuild==null?-1:m.selectionBuild.phase);}
        if(m!=null){s.put("horizonQueriesBuilt",m.horizonQueriesBuilt);s.put("horizonQueryCacheHits",m.horizonQueryCacheHits);s.put("horizonQueriesDeferred",m.horizonQueriesDeferred);}
        if(m!=null&&m.frustumCache!=null){s.put("frustumCacheVersion","draw-matrices-mesh-regions-v2");s.put("frustumTests",m.frustumCache.tests);s.put("frustumCacheHits",m.frustumCache.hits);
            s.put("frustumRegions",LodFrustumCache.REGIONS);s.put("frustumRegionTests",m.frustumCache.regionTests);s.put("frustumRegionAccepts",m.frustumCache.regionAccepts);s.put("frustumRegionRejects",m.frustumCache.regionRejects);}
        if(m!=null&&m.visibilityState!=null){s.put("visibilityCacheVersion","draw-bounds-view-horizon-v2");s.put("visibilityBuilds",m.visibilityState.builds);s.put("visibilityReuses",m.visibilityState.reuses);s.put("drawListReuses",m.drawListReuses);}
        if(m!=null){s.put("horizonDrawProofVersion","native-ray-prism-v3");s.put("horizonDrawReadyFrames",m.horizonDrawReadyFrames);s.put("horizonDrawBlockedFrames",m.horizonDrawBlockedFrames);s.put("horizonActiveNativeColumns",m.horizonColumns.size());s.put("horizonProofsRetired",m.horizonProofsRetired);}
        if(m!=null){s.put("clientBlockEditEvents",m.clientBlockEditEvents);s.put("horizonInvalidationEvents",m.horizonInvalidationEvents);s.put("horizonPolicyRevision",m.horizonPolicyRevision);s.put("clientSnapshotsRetained",m.clientSampleCache.size());s.put("clientSampleReplays",m.clientSampleReplays);}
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
        s.put("qualityVersion",m!=null&&m.flatProfile!=null?"blocky-flat-projection-v5":"blocky-projected-horizon-v6");s.put("lodQuality",Config.lodQuality);
        s.put("overviewDetailPolicy",LodOverviewDetail.POLICY);
        s.put("satelliteDetail",Config.lodSatelliteDetail);
        s.put("projectionErrorBoundVersion",LodView.ERROR_BOUND_VERSION);
        s.put("coarseSampling","nested-representatives-v1");
        s.put("viewDemandVersion",LodView.DEMAND_VERSION);
        s.put("isolatedDensityChecksPerLevel",LodGenerator.isolatedLevels());
        s.put("isolatedRawSamples",LodGenerator.isolatedRawSamples.get());
        s.put("isolatedRawMismatches",LodGenerator.isolatedRawMismatches.get());
        s.put("cpuDensityFieldsPrepared",LodDensityNoise.preparedFields());
        if(m!=null){s.put("densityWorkerLimit",LodGenerator.sparseLimit(m));s.put("generationQueueLimit",m.generationQueueLimit());}
        if(m!=null){s.put("overviewDetailBlend",m.flatProfile==null?LodOverviewDetail.blend(m.altitudeGap(),m.view.scale()):0);
            s.put("farSelectionPixelTarget",m.selectionFarQuality>0?LodView.REFERENCE_FOCAL/m.selectionFarQuality:0);}
        s.put("occlusionRefinementPolicy","whole-world-envelope-all-directions-v2");
        s.put("meshHeightSnapshotPolicy",LodMesher.HEIGHT_SNAPSHOT_POLICY);
        s.put("refinementFrontierPolicy","exact-data-no-preview-meshes-v3");
        s.put("loadingPreviewPolicy","complete-distant-terrain-8px-low-zoom-v3");
        s.put("retainedCoverageCellPixels",16);s.put("retainedCoverageMetric","unzoomed-focal-cell-over-range");
        s.put("retainedCachePolicy","range-and-pressure-v1");
        if(m!=null){s.put("retainedCacheTileLimit",m.retainedCacheTileLimit);s.put("evictedTiles",m.evictedTiles);s.put("evictedPreviouslyDrawnTiles",m.evictedPreviouslyDrawnTiles);}
        s.put("initialCoverageCellPixels",COVERAGE_TARGET_CELL_PIXELS);
        if(m!=null)s.put("radialSeedCoverage",m.radialSeedCoverage());
        if(m!=null){s.put("loadingCoveragePending",m.loadingCoverage);s.put("loadingCoveragePublished",m.selectedLoadingCoverage);s.put("initialCoverageSeconds",m.initialCoverageSeconds);}
        if(m!=null){int detailed=0;for(LodTile t:m.drawTiles)if(t.vegetation!=null)++detailed;s.put("detailedTreeTiles",detailed);}
        if(m!=null){s.put("horizonCulledTiles",m.statHorizonCulled);s.put("horizonProofs",m.horizonProofs.size());s.put("horizonOpaquePatches",m.horizon.occluders());s.put("horizonBlockedNativeColumns",m.horizonBlockedNativeColumns);}
        if(m!=null){s.put("cacheSnapshotRegionsPending",m.cacheSaves.size()+(m.currentCacheSave==null?0:1));
            s.put("cacheWritesPending",CACHE_WRITES_PENDING.get());s.put("cacheSnapshotMaxMicros",m.maxCacheSnapshotMicros);}
        s.put("projectionDetailScale",m==null?1:m.view.scale());s.put("zoom",LodZoom.magnification());
        if(m!=null&&m.radialSeedCoverage()){
            s.put("zoomDetailLimit",m.selectedZoomDetailLimit);
            s.put("terrainZoomTarget",m.view.magnification());
            s.put("zoomRefinementPending",m.zoomRefinementPending());
            s.put("finalZoomTileRequests",m.finalZoomTileRequests);
            s.put("visibleZoomGroups", m.visibleZoomGroups);
            s.put("pendingZoomGroups", m.pendingZoomGroups);
            s.put("zoomPromotionRequests", m.zoomPromotionRequests);
            s.put("firstFinalZoomGroupSeconds", m.firstFinalZoomGroupSeconds);
            s.put("zoomViewRestarts", m.zoomViewRestarts);
            s.put("zoomViewRestores", m.zoomViewRestores);
        }
        s.put("distanceDetailScale",distanceDetailScale());s.put("effectiveLodQuality",Config.lodQuality*distanceDetailScale());
        if(m!=null){s.put("farSelectionQuality",m.selectionFarQuality);s.put("oneBlockBand",m.nearOne);
            s.put("twoBlockBand",m.nearTwo);s.put("fourBlockBand",m.nearFour);}
        if(m!=null){s.put("nearPriorityRequests",m.nearPriorityRequests);s.put("backgroundRequests",m.backgroundRequests);s.put("outwardCoverageRequests",m.outwardCoverageRequests);}
        s.put("sparseSurfaceSamples",LodGenerator.sparseSamples.get());s.put("densityWorkerPending",LodGenerator.sparseOutstanding.get());
        s.put("densityGpuPending",LodGenerator.gpuOutstanding());s.put("densityCpuBackpressureSamples",LodGenerator.cpuBackpressureSamples.get());
        s.put("checkedSparsePending", LodGenerator.checkedSparsePending());
        s.put("checkedSparseDispatched", LodGenerator.checkedSparseDispatched.get());
        s.put("directFineSparseSamples", LodGenerator.directFineSparseSamples.get());
        s.put("densityThreads",LodGenerator.workerCount());s.put("directSparseSamples",LodGenerator.directSparseSamples.get());s.put("reusedSparseSamples",LodSample.reused.get());s.put("maxVerticalStepBlocks",16);
        s.put("isolatedDensityChecks",LodGenerator.isolationSamples.get());s.put("isolatedDensityMismatches",LodGenerator.isolationMismatches.get());
        s.put("gpuNoise",LodGpuNoise.snapshot());s.put("gpuNoiseValidated",LodGenerator.gpuValidated.get());
        if(m!=null)s.put("speedupLoadingSlices",m.speedupSlices);
        s.put("gpuNoiseMismatches",LodGenerator.gpuMismatches.get());s.put("gpuNoiseRawBitDifferences",LodGenerator.gpuRawDifferences.get());
        s.put("nativeMeshingDeferred",nativeBeyondView());
        s.put("generatedSamples",LodGenerator.generated.get());s.put("generationSeconds",LodGenerator.generationNanos.get()/1e9);
        if(m!=null)s.put("depthTargetBytes",m.gpu.depthBytes());
        if(m!=null){s.put("epoch",m.epoch);s.put("anchorX",m.anchorX);s.put("anchorZ",m.anchorZ);}
        if(m!=null){s.put("selectionRevisions",m.selectionRevisions);s.put("selectionChangedAreaBlocks",m.selectionChangedArea);
            s.put("selectionPasses",m.selectionPasses);s.put("selectionMaxMicros",m.maxSelectionMicros);}
        if(m!=null){double area=0,exact=0,good=0;int complete=0,near=0,nearComplete=0,visible=0,visibleReady=0;
            int[] visibleLevels=new int[MAX_LEVEL+1];
            for(LodTile t:m.leaves){double w=(double)(1<<t.level)*(1<<t.level);area+=CELL_COUNT*w;exact+=t.exact*w;good+=t.goodCells()*w;if(t.isCompleteFor())++complete;
                if(Double.isFinite(t.workPriority)){++visible;++visibleLevels[t.level];boolean ready=t.covered||coverageMeshReady(t);
                    if(ready)++visibleReady;if(t.selectionDistance<=2048){++near;if(ready)++nearComplete;}}}
            s.put("selectedTiles",m.leaves.size());s.put("completeTiles",complete);
            s.put("nearSelectedTiles",near);s.put("nearReadyTiles",nearComplete);
            s.put("visibleSelectedTiles",visible);s.put("visibleReadyTiles",visibleReady);s.put("visibleLeavesPerLevel",visibleLevels);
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
        s.put("loadingFogEnabled",Config.lodLoadingFog);
        if(m!=null&&Config.lodLoadingFog){
            s.put("loadingFogVisibleCoverageBlocks",m.visibleFogCoverage);
            s.put("loadingFogTargetBlocks",m.loadingFog.target());
            s.put("loadingFogStartBlocks",m.loadingFog.start());
            s.put("loadingFogEndBlocks",m.loadingFog.end());
        }
        if(m!=null){s.put("surfaceChunks",m.store.tiles.size());s.put("drawnChunks",m.statDrawnTiles);s.put("drawnTriangles",m.gpu.indexed()?m.gpu.submittedVertices/2:m.statDrawnVertices/3);s.put("selectedTriangles",m.gpu.triangleCount(m.statDrawnVertices));s.put("submittedVertices",m.gpu.submittedVertices);s.put("submittedDraws",m.gpu.submittedDraws);s.put("selectedVertices",m.statDrawnVertices);s.put("nativeHandoffs",m.statMaskFull);s.put("loadingFallbacks",m.statMaskPartial);s.put("gpuBytes",m.gpu.usedBytes());s.put("gpuCapacityBytes",m.gpu.capacityBytes());s.put("samples",m.statSamplesApplied);s.put("coverage",m.coverage);s.put("ioPending",m.ioOutstanding.get());s.put("meshPending",Math.max(0,m.meshInFlight.get()-m.meshResults.size()));s.put("generationPending",LodGenerator.queued.get());}
        if(m!=null&&m.savedRegions!=null){
            s.put("anvilFileProbes",m.savedRegions.fileProbes());
            s.put("anvilCachedMisses",m.savedRegions.cachedMisses());
        }
        if(m!=null){
            s.put("neighborInvalidationSignals",m.store.neighborInvalidationSignals);
            s.put("neighborInvalidationPasses",m.store.neighborInvalidationPasses);
        }
        if(m!=null){s.put("indexedQuads",m.gpu.indexed());s.put("gpuIndexBytes",m.gpu.indexBytes());s.put("gpuCommandBytes",m.gpu.commandBytes());s.put("commandBuilds",m.gpu.commandBuilds);s.put("commandReuses",m.gpu.commandReuses);s.put("commandRegionReuses",m.gpu.commandRegionReuses);s.put("commandRegionScans",m.gpu.commandRegionScans);s.put("compactions",m.gpu.compactions);s.put("meshFailures",m.statMeshFailures);}
        return s;
    }

    /** Explicit diagnostic snapshots only; never called by the normal frame loop. */
    public static Map<String,Object> selectionDiagnostics() {
        Map<String,Object> result=new LinkedHashMap<>();LodManager m=instance;
        if(m==null)return result;
        result.put("camera",new double[]{m.lastEyeX,m.lastEyeY,m.lastEyeZ});
        Matrix4f p=m.mvpMat;
        result.put("mvp",new float[]{p.m00,p.m01,p.m02,p.m03,p.m10,p.m11,p.m12,p.m13,p.m20,p.m21,p.m22,p.m23,p.m30,p.m31,p.m32,p.m33});
        Set<Long> drawn=new HashSet<>();for(LodTile tile:m.visible)drawn.add(tile.key);
        List<double[]> tiles=new ArrayList<>();
        for(LodTile tile:m.leaves) {
            int size=tileSizeBlocks(tile.level);
            tiles.add(new double[]{tile.tx*(double)size,tile.tz*(double)size,size,tile.level,
                    tile.meshMinY,tile.meshMaxY,tile.known,tile.exact,tile.gpuVertexCount,drawn.contains(tile.key)?1:0});
        }
        result.put("tileColumns",Arrays.asList("x","z","size","level","minY","maxY","known","exact","vertices","drawn"));
        result.put("tiles",tiles);
        List<double[]> draws=new ArrayList<>();
        for(LodTile tile:m.drawTiles){int size=tileSizeBlocks(tile.level);
            draws.add(new double[]{tile.tx*(double)size,tile.tz*(double)size,size,tile.level,tile.meshMinY,tile.meshMaxY,
                    tile.known,tile.exact,tile.gpuVertexCount,drawn.contains(tile.key)?1:0,tile.drawCoverageMask});}
        result.put("drawTileColumns",Arrays.asList("x","z","size","level","minY","maxY","known","exact","vertices","drawn","coverageMask4x4"));
        result.put("drawTiles",draws);return result;
    }

    public static Map<String,Object> readinessDiagnostics() {
        Map<String,Object> result=new LinkedHashMap<>();LodManager m=instance;if(m==null)return result;
        result.put("unpublishedDemand",m.hasUnpublishedDemand());result.put("selectionPhase",m.selectionBuild==null?-1:m.selectionBuild.phase);
        result.put("clientBlockEditEvents",m.clientBlockEditEvents);result.put("horizonPolicyRevision",m.horizonPolicyRevision);
        int noRegion=0,loading=0,backoff=0,requested=0,unrequested=0,badCount=0;
        int incomplete=0,missingMesh=0,badMesh=0,staleMesh=0;
        List<String> examples=new ArrayList<>();long now=System.currentTimeMillis();
        for(LodTile t:m.leaves) {
            if(!t.covered){
                if(!t.isCompleteFor())++incomplete;
                if(!t.hasMesh())++missingMesh;
                else if(!t.meshGood)++badMesh;
                if(t.meshedVersion!=t.meshInputVersion)++staleMesh;
            }
            if(t.isCompleteFor()||t.level<=4)continue;
            LodStore.Region r=m.store.regions.get(regionKeyOf(t.level,t.tx,t.tz));
            if(r==null){++noRegion;continue;}if(r.state!=LodStore.REGION_LOADED){++loading;continue;}
            int centers=0;for(byte f:t.flags)if((f&LodTile.CENTER)!=0)++centers;
            if(centers!=t.exact)++badCount;
            for(int i=0;i<CELL_COUNT;++i)if((t.flags[i]&LodTile.CENTER)==0) {
                int cx=coarseSampleChunk(t.level,t.tx,i&15),cz=coarseSampleChunk(t.level,t.tz,i>>4);
                Long value=m.requested.get(chunkKey(cx,cz));
                if(value==null)++unrequested;else if(value<0)++backoff;else ++requested;
                if(examples.size()<4)examples.add(t.level+":"+cx+","+cz+" request="+value+" age="+(value==null?0:now-value)+" selectedLevel="+m.generationLevel(cx,cz));
                break;
            }
        }
        result.put("missingRegion",noRegion);result.put("loadingRegion",loading);result.put("backoff",backoff);
        result.put("requested",requested);result.put("unrequested",unrequested);result.put("counterMismatch",badCount);
        result.put("mainQueue",m.mainQueue.size());result.put("meshResults",m.meshResults.size());
        result.put("incompleteLeaves",incomplete);result.put("missingMeshes",missingMesh);
        result.put("badMeshes",badMesh);result.put("staleMeshes",staleMesh);result.put("coverage",m.coverage);
        result.put("examples",examples);return result;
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
        LodLongSet held=m.heldNativeColumns,present=m.nativeMaskScratch;
        held.clear();present.clear();
        LodHooks.RenderView nativeView=(LodHooks.RenderView)mc.renderGlobal;
        int columns=nativeView.claritas$columnCount();
        double nativeFogExtentSquared=0;
        boolean trackFog=Config.lodLoadingFog;
        for(int i=0;i<columns;++i){Chunk c=nativeView.claritas$chunk(i);if(c==null||c.isEmpty()||LodHooks.version(c)==0)continue;
            long key=chunkKey(c.xPosition,c.zPosition);present.add(key);
            boolean neighbors=hasNeighborData(c.xPosition,c.zPosition);
            boolean ready=(neighbors||m.nativeOwners.get(key)==c)
                    &&nativeView.claritas$drawableColumn(c);
            if(ready)m.nativeOwners.put(key,c);else m.nativeOwners.remove(key);
            // A half-built column can already contain water: drawing that over the
            // complete LOD water composites it twice and makes a bright loading band.
            // A surface proxy cannot stand in for the volume the camera is in.
            // Keep available native sections around the player during join and teleport.
            boolean local=Math.max(Math.abs(c.xPosition-cx),Math.abs(c.zPosition-cz))<=2;
            boolean useLod=(flatOverhead || (!local && !ready)) && m.hasDrawnLod(c.xPosition,c.zPosition);
            if(useLod)held.add(key);
            boolean nativeDrawn=ready&&!useLod;
            if(trackFog&&nativeDrawn){
                double dx=Math.abs(c.xPosition*16d+8-mc.renderViewEntity.posX)+8;
                double dz=Math.abs(c.zPosition*16d+8-mc.renderViewEntity.posZ)+8;
                nativeFogExtentSquared=Math.max(nativeFogExtentSquared,dx*dx+dz*dz);
            }
            markRealChunkDrawn(c.xPosition,c.zPosition,nativeDrawn);
        }
        if(trackFog)m.nativeFogExtent=(float)Math.sqrt(nativeFogExtentSquared);
        m.nativeOwners.retainKeys(present);
        m.retireHorizonSources(present);
        endFrameMask();
        // Unload marks the section dirty, but its uploaded native mesh can
        // survive until the rebuild. Exclude absent columns from the same
        // draw list that supplies the LOD mask, even while retiring those meshes.
        present.removeAll(held);
        if(!present.equals(m.nativeDrawColumns)) {
            m.nativeMaskScratch=m.nativeDrawColumns;m.nativeDrawColumns=present;
            ++m.nativeOwnershipRevision;
            ++LodHooks.terrainRevision;
        }
        m.maskRevision=LodHooks.terrainRevision+LodHooks.clientDataRevision;
    }
    private static LodManager instance;
    /** Debug: keep everything (incl. the pushed-out fog) but don't draw LOD terrain. */
    private static final boolean DEBUG_NO_DRAW = Boolean.getBoolean("neodymium.lod.debugNoDraw");
    private static final AtomicInteger EPOCHS = new AtomicInteger();

    private static final long SELECT_INTERVAL_MS = 400;
    private static final boolean SLICED_SELECTION=Boolean.parseBoolean(System.getProperty("neodymium.lod.slicedSelection","true"));
    private static final long FRAME_WORK_BUDGET_NANOS=Math.max(500,Math.min(4500,Integer.getInteger("neodymium.lod.frameWorkBudgetMicros",4500)))*1000L;
    private long workLimit(long original){return Math.min(interFrameWorkLimit,original*LodLoading.frameBudget(FRAME_WORK_BUDGET_NANOS)/4_500_000L);}
    private static final Comparator<LodTile> DISTANCE_ORDER=(a,b)->Double.compare(a.selectionDistance,b.selectionDistance);
    private static final Comparator<LodTile> WORK_ORDER=(a,b)->Double.compare(a.workPriority,b.workPriority);
    private static final long REGION_EVICT_MS = 20_000;
    // Arrays dominate cached CPU tile data. This is a soft limit for UNUSED
    // regions, leaving active demand intact and room for the game/worker heap.
    private final int retainedCacheTileLimit=(int)Math.max(16384,Math.min(262144,Runtime.getRuntime().maxMemory()/(3L*9*1024)));
    private long evictedTiles,evictedPreviouslyDrawnTiles;
    private static final long SAVE_INTERVAL_MS = 20_000;
    private static final int MAX_IO_OUTSTANDING = 256;
    private static final int MAX_GEN_OUTSTANDING = 192;
    private static final int MAX_MESH_OUTSTANDING = 48;
    private static final long MESH_REBUILD_MIN_MS = 750;
    // One writer across world epochs preserves ordering even if a slow disk
    // outlives a world's shutdown deadline. Generation reads use a separate pool.
    private static final ExecutorService CACHE_WRITER=Executors.newSingleThreadExecutor(daemon("Neodymium LOD cache writer"));
    private static final AtomicInteger CACHE_WRITES_PENDING=new AtomicInteger();

    private final World world;
    private final int dimension;
    private final int epoch;
    private final File cacheDir;  // null = no disk cache
    private final File saveDir;   // null = no world save access (multiplayer)
    private final LodSavedRegions savedRegions;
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
    private final LodMesher.PayloadPool meshPayloads = new LodMesher.PayloadPool();
    private final ThreadLocal<LodMesher> meshers = ThreadLocal.withInitial(() -> new LodMesher(meshPayloads));
    private final ConcurrentLinkedQueue<Runnable> mainQueue = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<RegionSave> cacheSaves=new ArrayDeque<>();
    private final Set<LodStore.Region> cacheSaveQueued=Collections.newSetFromMap(new IdentityHashMap<>());
    private RegionSave currentCacheSave;
    private double maxCacheSnapshotMicros;
    private static final class RegionSave {
        final LodStore.Region region;
        final List<LodTile> tiles;
        final List<LodRegionIO.TileData> snapshot;
        int next;
        RegionSave(LodStore.Region region){
            this.region=region;tiles=new ArrayList<>(region.tiles);snapshot=new ArrayList<>(tiles.size());
        }
    }
    private final ConcurrentLinkedQueue<LodMesher.Result> meshResults = new ConcurrentLinkedQueue<>();
    private long nextGpuUploadRetryNanos;
    private boolean reclaimBeforeUploadRetry;
    private final AtomicInteger ioOutstanding = new AtomicInteger();
    // One slot from submission until upload or discard, including retry and worker handoff.
    private final AtomicInteger meshInFlight = new AtomicInteger();
    private final AtomicLong seq = new AtomicLong();

    /** chunk key -> time requested (ms). Negative = unavailable until -time. */
    private final LodLongMap<Long> requested = new LodLongMap<>();
    private final LinkedHashSet<Long> dirtyClientChunks = new LinkedHashSet<>();
    private final LodLongSet clientSamples = new LodLongSet();
    private final LodClientSampleCache clientSampleCache=new LodClientSampleCache(4096);
    private long clientSampleReplays;
    private final LodLongMap<short[]> clientSurfaceBottom = new LodLongMap<>();
    private final LodLongSet heldNativeColumns = new LodLongSet();
    private final LodLongMap<Chunk> nativeOwners=new LodLongMap<>();
    private LodLongSet nativeDrawColumns=new LodLongSet();
    private LodLongSet nativeMaskScratch=new LodLongSet();
    private LodLongSet drawTileKeys = new LodLongSet();
    private LodLongSet splitTiles = new LodLongSet();
    private LodLongSet blockedRefinement = new LodLongSet();
    private LodLongSet loadingMeshTiles=new LodLongSet();
    private List<LodTile> loadingPreviewWork=new ArrayList<>();
    private List<LodTile> meshScanPreviews;
    private static final int COVERAGE_TARGET_CELL_PIXELS=8;
    private static final double LOADING_COVERAGE_QUALITY=LodView.REFERENCE_FOCAL/COVERAGE_TARGET_CELL_PIXELS;
    private boolean loadingCoverage=true,selectedLoadingCoverage,wasLowAltitudeZoom;
    private final long createdNanos=System.nanoTime();
    private double initialCoverageSeconds=-1;
    private int observedLodDistance=Config.lodDistance;
    private long clientRefreshes;
    private long neighborRevision=Long.MIN_VALUE;
    private final LodLongMap<Boolean> neighborData=new LodLongMap<>();

    /** Draw the loaded columns assigned to native terrain for this frame. */
    public static boolean useNativeColumn(int cx, int cz) {
        return !Config.lodEnabled || instance == null || instance.nativeDrawColumns.contains(chunkKey(cx, cz));
    }

    private boolean hasDrawnLod(int cx, int cz) {
        for (int l=0; l<=MAX_LEVEL; ++l) {
            long key=tileKey(l,cx>>l,cz>>l);
            if(drawTileKeys.contains(key)) {
                LodTile t=store.tiles.get(key);
                if(t!=null && !t.covered && t.hasMesh() && t.meshGood && t.drawCoversChunk(cx,cz)) {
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

    private List<LodTile> leaves = new ArrayList<>();
    private List<LodTile> workLeaves=new ArrayList<>(),focusLeaves=new ArrayList<>();
    private List<LodTile> visible = new ArrayList<>(),previousVisible=new ArrayList<>();
    private long visibilityRevision, drawGeometryRevision;
    private final LodVisibilityState visibilityState=new LodVisibilityState();
    private long drawTilesRevision,drawMaskRevision,visibleMaskRevision;
    private long drawListReuses;
    /**
     * What is drawn: the wanted {@link #leaves}, except where a leaf has no usable mesh yet. There its parent
     * (or its children) is drawn instead, so moving never opens holes while finer tiles are built.
     */
    private List<LodTile> drawTiles = new ArrayList<>();
    private final FrustumHelper frustum = new FrustumHelper();
    private final LodFrustumCache frustumCache = new LodFrustumCache(frustum);
    private LodView view = new LodView();
    private TerrainHorizon horizon = new TerrainHorizon();
    private TerrainHorizon spareHorizon=new TerrainHorizon();
    private long horizonNativeRevision=Long.MIN_VALUE;
    private float horizonRealFar;
    private int horizonBlockedNativeColumns;
    private record HorizonProof(Chunk chunk,long revision,int dataVersion,int low,int[] tops) {
        int maxTop(){int high=low;for(int top:tops)high=Math.max(high,top);return high;}
    }
    private final LodLongMap<HorizonProof> horizonProofs=new LodLongMap<>();
    private final LodLongSet horizonColumns=new LodLongSet();
    private int statHorizonCulled;
    private long horizonQueriesBuilt,horizonQueryCacheHits,horizonQueriesDeferred;
    private long horizonDrawReadyFrames,horizonDrawBlockedFrames,horizonProofsRetired;
    private long clientBlockEditEvents,horizonInvalidationEvents;
    private long selectedViewRevision=-1;
    private final Matrix4f mvMat = new Matrix4f(), projMat = new Matrix4f(), mvpMat = new Matrix4f();
    private final FloatBuffer fogColorBuf = BufferUtils.createFloatBuffer(16);
    private final float[] fogColor = new float[4];

    private double camX, camY, camZ;
    private double lastEyeX,lastEyeY,lastEyeZ;
    private volatile int generationCenterX,generationCenterZ;
    private volatile double generationHeight;
    private volatile LodLongSet generationLeaves=new LodLongSet();
    private long selectionRevisions;
    private long nativeCoverageStampSequence;
    private long retainedDetailSequence,retainedDetailStamp;
    private long nearPriorityRequests,backgroundRequests,outwardCoverageRequests;
    private long finalZoomTileRequests;
    private double selectionQuality;
    private double selectionFarQuality,nearOne,nearTwo,nearFour;
    private double selectionChangedArea;
    int worldEpoch() { return epoch; }
    int worldDimension() { return dimension; }
    /** Coarse generated samples are never admitted to finer cells. Existing/saved terrain wins. */
    int generationLevel(int cx,int cz) {
        LodLongSet selected=generationLeaves;
        for(int l=0;l<=MAX_LEVEL;++l)if(selected.contains(tileKey(l,cx>>l,cz>>l)))return l;
        return -1;
    }
    boolean sparseAtLevel(int level){return level>=3 || generationHeight>512 && level>=2;}
    boolean highAltitude(){return generationHeight>512;}
    int generationQueueLimit(){return highAltitude()?1024:MAX_GEN_OUTSTANDING;}
    boolean useSurfaceGenerator(int cx,int cz) {
        return Math.max(Math.abs(cx-generationCenterX),Math.abs(cz-generationCenterZ))>=24;
    }
    /** Distance of the real terrain's far clipping plane (last frame). */
    private float realFar = Float.MAX_VALUE;
    private float realNear;
    private double lastSelectX = Double.NaN, lastSelectY, lastSelectZ;
    private long lastSelectMs, lastEvictMs, lastSaveMs;
    private int anchorX, anchorZ;
    private boolean frameDrawn;
    /** Published draw coverage around the camera and within its current view. */
    private float coverage,visibleFogCoverage,nativeFogExtent;
    private final LodLoadingFog loadingFog=new LodLoadingFog();

    // Stats
    private double statRenderMicros, statTickMicros;
    private int statDrawnTiles, statDrawnVertices;
    private double statFurthestVisible;
    private long statSamplesApplied, statMeshFailures;
    private final int[] statLeavesPerLevel = new int[MAX_LEVEL + 1];

    private LodManager(World world, File cacheDir, File saveDir, LodVisitedRegions visited, boolean canGenerate,WorldInfo terrainInfo) {
        this.world = world;
        this.dimension = world.provider.dimensionId;
        this.epoch = EPOCHS.incrementAndGet();
        this.cacheDir = cacheDir;
        this.saveDir = saveDir;
        this.savedRegions = saveDir == null ? null : new LodSavedRegions(saveDir, visited);
        this.canGenerate = canGenerate;
        FlatGeneratorInfo flat=terrainInfo.getTerrainType()==WorldType.FLAT
                ?FlatGeneratorInfo.createFlatGeneratorFromString(terrainInfo.getGeneratorOptions()):null;
        this.decorateSamples=flat==null||flat.getWorldFeatures().containsKey("decoration");
        this.flatProfile=flat!=null&&!decorateSamples?new FlatLodProfile(flat):null;
        this.store = new LodStore(this::loadRegion, flatProfile!=null);
        this.ioExec = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new PriorityBlockingQueue<>(), daemon("Neodymium LOD IO"));
        int meshThreads = meshWorkerCount();
        this.meshExec = new ThreadPoolExecutor(meshThreads, meshThreads, 30, TimeUnit.SECONDS, new PriorityBlockingQueue<>(), daemon("Neodymium LOD Mesher"));
        LodGenerator.reset(this, epoch);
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
    private static int meshWorkerCount(){
        int cores=Runtime.getRuntime().availableProcessors(),normal=Math.max(1,Math.min(3,cores/3));
        return LodLoading.turbo()?Math.max(normal,Math.min(8,cores/2)):normal;
    }
    public static void applyMeshWorkerCount(){
        LodManager manager=instance;if(manager==null)return;
        ThreadPoolExecutor pool=(ThreadPoolExecutor)manager.meshExec;int count=meshWorkerCount();
        if(count>pool.getMaximumPoolSize()){pool.setMaximumPoolSize(count);pool.setCorePoolSize(count);}
        else {pool.setCorePoolSize(count);pool.setMaximumPoolSize(count);}
    }
    static boolean allowsSyntheticDecoration(){return instance==null||instance.decorateSamples;}

    public static void onSettingsChanged() {
        if(instance!=null){
            if(Config.lodDistance>instance.observedLodDistance)instance.loadingCoverage=true;
            instance.observedLodDistance=Config.lodDistance;
            instance.selectionBuild=null;instance.lastSelectMs=0;instance.maskRevision=Long.MIN_VALUE;instance.splitTiles.clear();instance.blockedRefinement.clear();
        }
    }

    public static boolean isActive() {
        return instance != null && Config.lodEnabled;
    }

    public static boolean usefulCoverageReady(){
        LodManager m=instance;
        return m!=null&&Config.lodEnabled&&m.initialCoverageSeconds>=0&&!m.loadingCoverage;
    }

    private boolean radialSeedCoverage(){
        return SLICED_SELECTION&&flatProfile==null&&canGenerate&&Config.lodGenerate;
    }

    private boolean zoomRefinementPending(){
        return radialSeedCoverage()&&(zoomDetailLimit!=selectedZoomDetailLimit||view.magnification()>zoomDetailLimit);
    }
    /** Full-detail terrain is wholly outside its clipping plane at this altitude. */
    public static boolean nativeBeyondView(){
        LodManager m=instance;
        return m!=null && Config.lodEnabled && m.gpuReady
                &&(m.useFlatOverheadLod() || m.altitudeGap()>m.realFar*1.25
                ||!m.view.visible(-512,-512,1024,m.camY));
    }

    /** Called when the player's world changes (null = left the world). Client thread. */
    public static void onWorldChanged(World newWorld) {
        LodLoading.setTurbo(false);
        if (instance != null) {
            instance.shutdown();
            instance = null;
        }
        if (newWorld == null || !Config.lodEnabled || newWorld.provider == null || newWorld.provider.hasNoSky)
            return;
        Minecraft mc = Minecraft.getMinecraft();
        String key;
        File saveDir = null;
        LodVisitedRegions visited = null;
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
                if (ws != null && ws.getSaveHandler() instanceof SaveHandler) {
                    saveDir = ((SaveHandler) ws.getSaveHandler()).getWorldDirectory();
                    // The root Anvil directory and the residency tracker must belong to the same dimension.
                    if (newWorld.provider.dimensionId == 0 && ws.theChunkProviderServer instanceof LodHooks.ServerResidency residency)
                        visited = residency.claritas$visitedRegions();
                }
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
        instance = new LodManager(newWorld, cache, saveDir, visited, canGenerate,terrainInfo);
    }

    private static String sanitize(String s) {return s.replaceAll("[^A-Za-z0-9._-]", "_");}
    public static void onFrameStart() {
        makamys.neodymium.renderer.GpuBufferBudget.poll();
        if (instance != null)
            instance.frameDrawn = false;
    }

    public static void beginClientFrame(){
        if(instance!=null){
            instance.frameWorkNanos=0;instance.nativeFrameWorkNanos=0;
            if(Config.lodLoadingFog)instance.advanceLoadingFog();
        }
        // onFrameStart has two render callers; dispatch compute only once per actual client frame.
        if(LodGpuNoise.ENABLED){long elapsed=LodGpuNoise.pump();if(instance!=null)instance.frameWorkNanos+=elapsed;}
    }
    public static boolean serviceSpeedup(long remaining){
        LodManager m=instance;
        if(m==null||!Config.lodEnabled||!m.gpuReady||!m.frameDrawn)return false;
        ++m.speedupSlices;
        m.interFrameWorkLimit=m.frameWorkNanos+Math.min(remaining,4_500_000L);
        try{
            if(LodGpuNoise.ENABLED)m.frameWorkNanos+=LodGpuNoise.pump(true);
            m.serviceLoadingWork();
        }finally{
            m.interFrameWorkLimit=Long.MAX_VALUE;
        }
        return true;
    }
    public static long nativeRebuildAllowance(){
        LodManager m=instance;
        return m==null||!Config.lodEnabled?LodLoading.nativeBudget():Math.max(0,LodLoading.nativeBudget()-m.nativeFrameWorkNanos);
    }
    public static void chargeNativeRebuild(long elapsed){
        LodManager m=instance;
        if(m!=null&&Config.lodEnabled&&elapsed>0){m.nativeFrameWorkNanos+=elapsed;m.frameWorkNanos+=elapsed;}
    }

    public static void onClientTickStatic() {
        LodManager m = instance;
        if (m != null && Config.lodEnabled) {
            long now=System.nanoTime();if(now-m.lastClientTick<40_000_000L)return;m.lastClientTick=now;
            long t0 = System.nanoTime();
            m.tick();
            m.frameWorkNanos+=System.nanoTime()-t0;
            m.statTickMicros = m.statTickMicros * 0.95 + (System.nanoTime() - t0) / 1000.0 * 0.05;
        }
    }

    /** A chunk on the client changed (received, or a section was rebuilt). */
    public static void markClientChunkDirty(int cx, int cz) {
        if (instance != null) {
            instance.invalidateHorizonProof(chunkKey(cx,cz));
            instance.clientSampleCache.remove(chunkKey(cx,cz));
            instance.dirtyClientChunks.add(chunkKey(cx, cz));
        }
    }

    public static void markClientChunkReceived(int cx, int cz) {
        // A full packet makes neighboring columns eligible for authoritative sampling too.
        for(int dz=-1;dz<=1;++dz)for(int dx=-1;dx<=1;++dx)markClientChunkDirty(cx+dx,cz+dz);
    }

    public static void markClientBlockDirty(int cx,int cz,int x,int y,int z,int oldId,int oldMeta,int id,int meta) {
        LodManager m=instance;if(m==null)return;
        if(oldId==id&&oldMeta==meta)return;
        ++m.clientBlockEditEvents;
        long key=chunkKey(cx,cz);
        // Texture/metadata changes and edits outside the proved solid volume
        // cannot open that volume. Only a removed opaque voxel inside it can.
        // Unknown packet replacements still invalidate the whole column below.
        if(oldId!=id&&m.horizonProofs.containsKey(key))m.invalidateHorizonBlock(key,x,y,z,opaqueBlock(oldId)&&!opaqueBlock(id));
        if(!LodSampler.isSurface(oldId)&&!LodSampler.isSurface(id))return;
        // Leaf decay bookkeeping does not change its rendered species/texture.
        if(oldId==id && Block.blocksList[id] instanceof BlockLeaves && ((oldMeta^meta)&3)==0)return;
        short[] bottom=m.clientSurfaceBottom.get(chunkKey(cx,cz));
        if(bottom==null || y>=bottom[z<<4|x]){m.clientSampleCache.remove(key);m.dirtyClientChunks.add(key);}
    }
    private static boolean opaqueBlock(int id){return id>0&&id<Block.blocksList.length&&Block.blocksList[id]!=null&&Block.blocksList[id].isOpaqueCube();}
    private void invalidateHorizonBlock(long key,int x,int y,int z,boolean removedOpaque){
        if(!removedOpaque)return;
        HorizonProof proof=horizonProofs.get(key);
        if(proof!=null&&y>=proof.low&&y<proof.tops[(z/LodSolidPatches.SIZE)*LodSolidPatches.ACROSS+x/LodSolidPatches.SIZE])invalidateHorizonProof(key);
    }
    private void invalidateHorizonProof(long key){
        HorizonProof proof=horizonProofs.remove(key);if(proof==null)return;
        ++horizonInvalidationEvents;
        // Selection tests the entire [0,320] world envelope. A patch below
        // the eye cannot hide its upper bound and thus cannot coarsen that tree.
        for(int top:proof.tops)if(top>camY-.25){++horizonPolicyRevision;break;}
        horizon.reset(camX,camY,camZ);
    }

    /** Read-only target for the explicit disposable-fixture edit-hook diagnostic. */
    public static int[] diagnosticOccluderBlock(){
        LodManager m=instance;if(m==null)return null;int[] best=null;double nearest=Double.POSITIVE_INFINITY;boolean bestSilhouette=false;
        for(HorizonProof proof:m.horizonProofs.valueCollection()){
            if(!m.currentHorizonProof(chunkKey(proof.chunk.xPosition,proof.chunk.zPosition),proof))continue;
            for(int p=0;p<proof.tops.length;++p){
            int top=proof.tops[p];if(top<=proof.low)continue;
            boolean silhouette=top>m.camY+.25;if(bestSilhouette&&!silhouette)continue;
            int x=p%LodSolidPatches.ACROSS*LodSolidPatches.SIZE+1,z=p/LodSolidPatches.ACROSS*LodSolidPatches.SIZE+1;
            int y=Math.max(proof.low,Math.min(top-1,(int)m.camY));int id=proof.chunk.getBlockID(x,y,z);
            if(id!=Block.stone.blockID&&id!=Block.dirt.blockID&&id!=Block.grass.blockID)continue;
            int wx=proof.chunk.xPosition*16+x,wz=proof.chunk.zPosition*16+z;
            double distance=(wx-m.camX)*(wx-m.camX)+(wz-m.camZ)*(wz-m.camZ)+(y-m.camY)*(y-m.camY);
            if(silhouette&&!bestSilhouette||distance<nearest){nearest=distance;bestSilhouette=silhouette;best=new int[]{wx,y,wz,silhouette?1:0};}
            }
        }
        return best;
    }
    private boolean currentHorizonProof(long key,HorizonProof proof){
        return proof!=null&&horizonColumns.contains(key)&&world.getChunkFromChunkCoords(chunkKeyX(key),chunkKeyZ(key))==proof.chunk;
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

    /** The active linear world fog is shared by native geometry and the LOD shader. */
    public static void applyLoadingFog(float farPlaneDistance) {
        LodManager m = instance;
        if(m==null||!Config.lodEnabled)return;
        float end=m.loadingFog.end();
        if(end<=0||end>=farPlaneDistance)return;
        GL11.glFogf(GL11.GL_FOG_START,m.loadingFog.start());
        GL11.glFogf(GL11.GL_FOG_END,end);
    }

    private void advanceLoadingFog(){
        // A view change queues a new selection but the existing draw list is
        // still in use. Replace the fog frontier when that list is published.
        boolean moved=lastSelectMs!=0&&(Math.abs(camX-lastSelectX)>24||Math.abs(camZ-lastSelectZ)>24||Math.abs(camY-lastSelectY)>8);
        float frontier=radialSeedCoverage()||moved?coverage:visibleFogCoverage;
        float radius=LodSettings.radius();
        if(lastSelectMs!=0&&(camX!=lastSelectX||camZ!=lastSelectZ))
            frontier=Math.max(0,frontier-(float)Math.hypot(camX-lastSelectX,camZ-lastSelectZ));
        loadingFog.advance(System.nanoTime(),radius,frontier,nativeFogExtent);
    }

    // ------------------------------------------------------------------------------------------------
    // Data flow
    // ------------------------------------------------------------------------------------------------

    /** Hands a finished sample (or null = unavailable) from any thread to the client thread. */
    void offerSample(LodSample s, long chunkKey, int sampleEpoch) {
        offerSample(s, chunkKey, sampleEpoch, null);
    }

    void offerSample(LodSample s, long chunkKey, int sampleEpoch, LodVisitedRegions unvisited) {
        if (sampleEpoch != epoch) {LodSample.recycle(s);return;}
        mainQueue.add(() -> {
            try {
            int cx = chunkKeyX(chunkKey), cz = chunkKeyZ(chunkKey);
            if (generationLevel(cx, cz) < 0 || unvisited != null && unvisited.mightHaveLoaded(cx, cz)) {
                // A visit after admission must return through the saved/native lookup.
                requested.remove(chunkKey);
                return;
            }
            flatPending.remove(chunkKey);
            if (s != null) {
                requested.remove(chunkKey);
                applySample(s);
            } else {
                requested.put(chunkKey, -(System.currentTimeMillis() + 600_000));
            }
            } finally {LodSample.recycle(s);}
        });
    }
    void cancelSample(long key,int sampleEpoch){if(sampleEpoch==epoch)mainQueue.add(()->requested.remove(key));}

    private void drainMainQueue(long deadline) {
        if (mainQueue.isEmpty()) return;
        store.beginNeighborBatch();
        try {
            Runnable work;
            while (System.nanoTime() < deadline && (work = mainQueue.poll()) != null) work.run();
        } finally {
            store.endNeighborBatch();
        }
    }

    private int flatBaseHeight(){
        return flatProfile==null?-1:flatProfile.sample.height[0];
    }

    private void captureClientSample(Chunk chunk){
        applySample(LodSampler.sample(chunk,LodSample.SOURCE_CLIENT,flatBaseHeight()));
    }

    private final int[] sampleColors=new int[256],sampleAux=new int[256],sampleGroundColors=new int[256];
    private final short[] sampleTop=new short[256],sampleSide=new short[256],sampleGround=new short[256];

    private void applySample(LodSample s) {

        long key=chunkKey(s.chunkX,s.chunkZ);
        // An older asynchronous request must not undo a live block update.
        if(s.source!=LodSample.SOURCE_CLIENT && clientSamples.contains(key)){
            if(dirtyClientChunks.contains(key))return;
            LodSample authoritative=clientSampleCache.get(key);
            if(authoritative!=null){s=authoritative;++clientSampleReplays;}
            else {
                LodTile fine=store.tiles.get(tileKey(0,s.chunkX,s.chunkZ));
                if(fine!=null&&fine.known==CELL_COUNT)return;
                // The retained marker cannot veto replacement data after both
                // the fine CPU tile and its bounded snapshot have been retired.
                clientSamples.remove(key);clientSurfaceBottom.remove(key);
            }
        }
        if(s.source==LodSample.SOURCE_CLIENT){clientSamples.add(key);clientSampleCache.put(key,s);}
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
        int[] colors = sampleColors, aux = sampleAux, groundColor = sampleGroundColors;
        short[] top = sampleTop, side = sampleSide, groundHeight = sampleGround;
        boolean uniform=s.minLevel>=4&&s.uniformSurface();
        for (int i = 0,limit=uniform?1:256; i < limit; i++) {
            if (s.height[i] <= 0) {
                colors[i]=aux[i]=groundColor[i]=0;top[i]=side[i]=groundHeight[i]=0;continue;
            }
            int biome = s.biome[i] & 255;
            int id = s.block[i], meta = s.meta[i] & 15;
            top[i] = (short) (id << 4 | meta);
            side[i] = (short) (s.sideBlock[i] << 4 | (s.sideMeta[i] & 15));
            groundHeight[i] = s.groundHeight[i];
            groundColor[i] = s.groundHeight[i] < s.height[i]
                    ? LodColors.topColor(s.groundBlock[i], s.groundMeta[i] & 15, biome) : 0;
            if (s.depth[i] > 0) {
                groundHeight[i]=(short)Math.max(0,s.height[i]-(s.depth[i]&255));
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
        store.applySample(s, colors, aux, top, side, groundHeight, groundColor, minLevel, System.currentTimeMillis(),uniform);
        if(s.source==LodSample.SOURCE_CLIENT){
            int publishedLevel=generationLevel(s.chunkX,s.chunkZ);
            LodTile published=publishedLevel<0?null:store.tiles.get(tileKey(publishedLevel,s.chunkX>>publishedLevel,s.chunkZ>>publishedLevel));
            if(published!=null&&published.covered&&published.waterCells>0)++nativeCoverageRevision;
        }
        selectionDirty=true;
        wakeMeshRequests();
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
                if (store.regions.get(r.key) == r){
                    store.mergeLoaded(r, result, System.currentTimeMillis());
                    selectionDirty=true;
                    wakeMeshRequests();
                }
            });
        });
    }

    private void saveRegion(LodStore.Region r) {
        saveRegion(r,false);
    }
    private void saveRegion(LodStore.Region r,boolean finalSnapshot) {
        if (flatProfile!=null || cacheDir == null || r.state != LodStore.REGION_LOADED || !r.dirty)
            return;
        if(!cacheSaveQueued.add(r)&&!finalSnapshot)return;
        r.dirty = false;
        // Keep tile references across eviction; copy immutable cell arrays only
        // under the render-frame budget. Later edits leave dirty=true for a
        // subsequent save, including edits made while this job is queued.
        cacheSaves.addLast(new RegionSave(r));
    }

    private void processCacheSaves(long deadline,boolean flush){
        while(System.nanoTime()<deadline&&(flush||CACHE_WRITES_PENDING.get()<2)){
            if(currentCacheSave==null)currentCacheSave=cacheSaves.pollFirst();
            if(currentCacheSave==null)return;
            RegionSave job=currentCacheSave;
            if(!flush&&job.next<job.tiles.size()){
                LodTile tile=job.tiles.get(job.next++);
                if(tile.known>0)job.snapshot.add(LodRegionIO.TileData.copyOf(tile));
                continue;
            }
            currentCacheSave=null;cacheSaveQueued.remove(job.region);
            File directory=cacheDir;
            CACHE_WRITES_PENDING.incrementAndGet();
            CACHE_WRITER.execute(()->{
                try{
                    // On world exit the old store is detached and no longer
                    // mutated. Finish those copies on the writer, avoiding a
                    // last large allocation burst on the client thread.
                    if(flush)while(job.next<job.tiles.size()){
                        LodTile tile=job.tiles.get(job.next++);
                        if(tile.known>0)job.snapshot.add(LodRegionIO.TileData.copyOf(tile));
                    }
                    job.tiles.clear();
                    LodRegionIO.write(directory,job.region.level,job.region.rx,job.region.rz,job.snapshot);
                }
                catch(Exception error){
                    System.out.println("[Neodymium LOD] Failed to write region: "+error);
                    mainQueue.add(()->{if(store.regions.get(job.region.key)==job.region)job.region.dirty=true;});
                }finally{CACHE_WRITES_PENDING.decrementAndGet();}
            });
        }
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
        int myEpoch = epoch;
        boolean gen = flatProfile==null && canGenerate && Config.lodGenerate;
        submitIO(10 + priority, () -> {
            try {
                LodSample s = readSavedChunk(cx, cz);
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

    private LodSample readSavedChunk(int cx, int cz) throws Exception {
        NBTTagCompound level=readSavedLevel(cx,cz);
        if(level==null || !level.hasKey("Sections"))return null;
        LodSample s=LodSampler.sampleNBT(level,cx,cz,LodSample.SOURCE_DISK,flatBaseHeight());
        if(!decorateSamples)return s;
        int missing=0;
        for(int z=0;z<2;++z)for(int x=0;x<2;++x) {
            NBTTagCompound origin=(x==1&&z==1)?level:readSavedLevel(cx+x-1,cz+z-1);
            if(origin==null || !origin.getBoolean("TerrainPopulated"))missing|=1<<(z*2+x);
        }
        if(missing!=0)LodDecorator.decorate(s,missing);
        return s;
    }

    private NBTTagCompound readSavedLevel(int cx, int cz) throws Exception {
        if (!savedRegions.hasFile(cx,cz)) return null;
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
        if (mc.theWorld != world || mc.renderViewEntity == null || mc.currentScreen instanceof GuiDownloadTerrain)
            return;
        camX = mc.renderViewEntity.posX;
        camY = mc.renderViewEntity.posY;
        camZ = mc.renderViewEntity.posZ;
        generationCenterX=(int)Math.floor(camX/16);generationCenterZ=(int)Math.floor(camZ/16);
        long now = System.currentTimeMillis();

        long workStart=System.nanoTime();
        long deadline = workStart + Math.max(0,Math.min(2_000_000L,workLimit(3_000_000L)-frameWorkNanos));
        drainMainQueue(deadline);

        processDirtyClientChunks(workStart + Math.max(0,workLimit(3_000_000L)-frameWorkNanos));

        generationHeight=altitudeGap();
        double movedX=Math.abs(camX-lastSelectX),movedY=Math.abs(camY-lastSelectY),movedZ=Math.abs(camZ-lastSelectZ);
        boolean moved = Double.isNaN(lastSelectX) || movedX>24 || movedZ>24 || movedY>8;
        double zoom=LodZoom.magnification();
        boolean lowAltitudeZoom=LodLoadingPriority.lowAltitudeZoom(generationHeight,zoom);
        boolean movedBeyondCoverage=movedX>1024||movedZ>1024||movedY>512;
        if(radialSeedCoverage()){
            if(movedBeyondCoverage||LodLoading.turbo()&&coverage<LodSettings.radius())loadingCoverage=true;
            if (loadingCoverage || zoom <= 1.05) {
                zoomDetailLimit = LodZoomViewTiers.FIRST_TIER;
                zoomViewTiers.clear();
                recoveringZoomDirection = false;
            } else {
                while(zoomDetailLimit>LodZoomViewTiers.FIRST_TIER&&zoom<=zoomDetailLimit/2)zoomDetailLimit/=2;
            }
        }else if(zoom>1.05&&!lowAltitudeZoom)loadingCoverage=false;
        else if((lowAltitudeZoom&&!wasLowAltitudeZoom)||movedBeyondCoverage)loadingCoverage=true;
        wasLowAltitudeZoom=lowAltitudeZoom;
        long terrainRevision=LodHooks.terrainRevision+LodHooks.clientDataRevision;
        boolean changed=selectionDirty||horizonNeedsRetry||terrainRevision!=selectedTerrainRevision
                ||camX!=lastSelectX||camY!=lastSelectY||camZ!=lastSelectZ;
        if(selectionBuild!=null&&(Math.abs(camX-selectionBuild.x)>64||Math.abs(camZ-selectionBuild.z)>64||Math.abs(camY-selectionBuild.y)>128
                ||view.scale()>selectionBuild.lens.scale()*2||selectionBuild.lens.scale()>view.scale()*2))selectionBuild=null;
        if (selectionBuild==null&&(lastSelectMs==0 || moved || selectedLoadingCoverage!=loadingCoverage
                || selectedViewRevision!=view.revision() || selectedZoomDetailLimit!=zoomDetailLimit
                || selectedZoomDetailCapped!=(radialSeedCoverage()&&!loadingCoverage&&view.magnification()>zoomDetailLimit)
                || changed&&now-lastSelectMs>SELECT_INTERVAL_MS)) {
            long selectStart=System.nanoTime();selectionDirty=false;
            updateAnchor();
            if(SLICED_SELECTION&&flatProfile==null){
                configureSelection();buildHorizon();selectionBuild=new SelectionBuild(now,terrainRevision);
            }else{
                select(now);
                ++selectionPasses;
                lastSelectMs=now;lastSelectX=camX;lastSelectY=camY;lastSelectZ=camZ;
                selectedViewRevision=view.revision();selectedTerrainRevision=terrainRevision;
                selectedOwnershipRevision=nativeOwnershipRevision;selectedHorizonPolicyRevision=horizonPolicyRevision;selectedNativeCoverageRevision=nativeCoverageRevision;selectedDrawPromotionRevision=drawPromotionRevision;
            }
            maxSelectionMicros=Math.max(maxSelectionMicros,(System.nanoTime()-selectStart)/1000d);
        }
        if(System.nanoTime()-workStart+frameWorkNanos<workLimit(3_500_000L))requestData(now);
        if(System.nanoTime()-workStart+frameWorkNanos<workLimit(3_500_000L))requestMeshes(now);

        if (now - lastEvictMs > 2000) {
            evict(now);
            lastEvictMs = now;
        }
        if (now - lastSaveMs > SAVE_INTERVAL_MS) {
            for (LodStore.Region reg : store.regions.valueCollection())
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
        if (Math.abs(ax - anchorX) > 16384 || Math.abs(az - anchorZ) > 16384 || (!gpuReady && (ax != anchorX || az != anchorZ))) {
            anchorX = ax;
            anchorZ = az;
            // Old origin groups remain drawable until their budgeted replacement
            // uploads. A teleport must not erase the complete terrain at once.
            for (LodTile t : store.tiles.valueCollection()) {
                ++t.meshInputVersion;
            }
        }
    }

    private void configureSelection(){
        selectionQuality=Config.lodQuality*distanceDetailScale();
        double q=Math.max(0,Math.min(1,(Config.lodQuality-32)/480d));
        nearOne=288+224*q;nearTwo=nearOne+96+160*q;nearFour=nearTwo+128+128*q;
        selectionFarQuality=Config.lodQuality<=128?selectionQuality:
                Math.max(128*distanceDetailScale(),Math.min(selectionQuality,128+Math.sqrt(Math.max(0,selectionQuality-128))*8));
        if(flatProfile==null){
            double scale=radialSeedCoverage()?view.scale()/LodZoomViewTiers.refinement(view.magnification(),zoomDetailLimit):view.scale();
            selectionFarQuality=LodOverviewDetail.quality(selectionFarQuality,altitudeGap(),scale,Config.lodSatelliteDetail);
        }
        double zoom=LodZoom.magnification();
        if(!radialSeedCoverage()&&(flatProfile!=null||(zoom>1.05&&!LodLoadingPriority.lowAltitudeZoom(altitudeGap(),zoom))||selectionFarQuality<=64))loadingCoverage=false;
        if(loadingCoverage)selectionFarQuality=LOADING_COVERAGE_QUALITY;
    }
    private void select(long now) {
        retainedDetailStamp=++retainedDetailSequence;
        loadingMeshTiles=new LodLongSet();loadingPreviewWork=new ArrayList<>();
        wakeMeshRequests();activeRegions.clear();buildHorizon();leaves.clear();configureSelection();refinementFrontierPending=false;blockedRefinement.clear();
        Arrays.fill(statLeavesPerLevel, 0);
        double maxDist = Config.lodDistance * 16.0;
        // Keep the original root at ordinary ranges; grow it with the requested
        // extent instead of visiting a quadratic grid of 8192-block roots.
        int top = Math.max(9, Math.min(MAX_LEVEL, 31-Integer.numberOfLeadingZeros(Math.max(1,Config.lodDistance-1))));
        store.maxLevel=top;
        int size = tileSizeBlocks(top);
        int minTx = (int) Math.floor((camX - maxDist) / size), maxTx = (int) Math.floor((camX + maxDist) / size);
        int minTz = (int) Math.floor((camZ - maxDist) / size), maxTz = (int) Math.floor((camZ + maxDist) / size);
        for (int tx = minTx; tx <= maxTx; tx++)
            for (int tz = minTz; tz <= maxTz; tz++)
                visit(top, tx, tz, maxDist, now);
        leaves.sort(DISTANCE_ORDER);
        workLeaves.clear();focusLeaves.clear();
        for(LodTile tile:leaves) {
            int span=tileSizeBlocks(tile.level);
            double height=tile.height[136]>0?tile.height[136]:128;
            double focus=view.focusDistance(tile.tx*(double)span-camX,tile.tz*(double)span-camZ,span,camY,height);
            tile.focus=focus<.18;tile.workPriority=LodLoadingPriority.priority(tile.selectionDistance,focus,surfaceNearFirst());
            workLeaves.add(tile);
        }
        workLeaves.sort(WORK_ORDER);
        // Filtering a stable sorted list gives exactly the same order as
        // sorting its focus subset again, including equal-priority ties.
        for(LodTile tile:workLeaves)if(tile.focus)focusLeaves.add(tile);
        LodLongSet selected=new LodLongSet(leaves.size());for(LodTile t:leaves)selected.add(t.key);
        finishSelection(selected,now,top,minTx,maxTx,minTz,maxTz,maxDist);
        selectedLoadingCoverage=loadingCoverage;
        if(loadingCoverage&&view.revision()>0){
            boolean any=false,complete=true;
            for(LodTile tile:workLeaves)if(Double.isFinite(tile.workPriority)){
                any=true;if(!tile.covered&&(blockedRefinement.contains(tile.key)||!coverageMeshReady(tile))){complete=false;break;}
            }
            if(any&&complete)completeLoadingCoverage();
        }
    }
    private void finishSelection(LodLongSet selected,long now,int top,int minTx,int maxTx,int minTz,int maxTz,double maxDist){
        if(!selected.equals(generationLeaves)){
            progressivePass=0;
            if(!generationLeaves.isEmpty()){
                for(TLongIterator it=selected.iterator();it.hasNext();){long k=it.next();if(!generationLeaves.contains(k)){double tileSpan=tileSizeBlocks(keyLevel(k));selectionChangedArea+=tileSpan*tileSpan;}}
                for(TLongIterator it=generationLeaves.iterator();it.hasNext();){long k=it.next();if(!selected.contains(k)){double tileSpan=tileSizeBlocks(keyLevel(k));selectionChangedArea+=tileSpan*tileSpan;}}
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
        holeDist = visibleHoleDist = maxDist;
        for (int tx = minTx; tx <= maxTx; tx++)
            for (int tz = minTz; tz <= maxTz; tz++)
                drawSelect(top, tx, tz, maxDist, now, false);
        coverage = (float) holeDist;
        visibleFogCoverage=(float)visibleHoleDist;
        drawTileKeys.clear();
        for(LodTile t:drawTiles){
            drawTileKeys.add(t.key);
            if(t.drawCoverageMask!=LodDrawSelection.FULL_DRAW_MASK){
                t.drawCoverageMask=LodDrawSelection.FULL_DRAW_MASK;
                ++drawMaskRevision;
            }
        }
        ++drawTilesRevision;
        maskRevision=Long.MIN_VALUE;
        for(TLongIterator it=splitTiles.iterator();it.hasNext();){
            long k=it.next();
            if(distToSquare(camX,camZ,(double)keyX(k)*tileSizeBlocks(keyLevel(k)),
                    (double)keyZ(k)*tileSizeBlocks(keyLevel(k)),tileSizeBlocks(keyLevel(k)))>maxDist)it.remove();
        }
        clientSamples.removeIf(k->Math.abs((long)chunkKeyX(k)*16-camX)>maxDist+512
                ||Math.abs((long)chunkKeyZ(k)*16-camZ)>maxDist+512);
        clientSurfaceBottom.retainKeys(clientSamples);
        clientSampleCache.retainKeys(clientSamples);
    }

    private static final class TileDemand {
        final LodTile tile;final double distance,priority;final boolean focus;
        TileDemand(LodTile tile,double distance,double focus,boolean nearFirst){this.tile=tile;this.distance=distance;this.focus=focus<.18;priority=LodLoadingPriority.priority(distance,focus,nearFirst);}
    }
    /** Main-thread work in a private next-selection context. Published lists stay intact until commit. */
    private final class SelectionBuild {
        final boolean coveragePass=loadingCoverage;
        final boolean radialCoverage=coveragePass&&radialSeedCoverage();
        final double x=camX,y=camY,z=camZ,radius=Config.lodDistance*16d;
        final double quality=selectionQuality,farQuality=selectionFarQuality,one=nearOne,two=nearTwo,four=nearFour;
        final long nativeRevision,viewRevision=view.revision();
        final long ownershipRevision=nativeOwnershipRevision,policyRevision=horizonPolicyRevision,coverageRevision=nativeCoverageRevision,promotionRevision=drawPromotionRevision;
        final LodView lens=new LodView(view);
        final int zoomLimit=zoomDetailLimit;
        final double zoomTarget=lens.magnification();
        final boolean moreZoomDetail=!coveragePass&&radialSeedCoverage()&&zoomTarget>zoomLimit;
        final double zoomRefinement=coveragePass||!radialSeedCoverage()?1:LodZoomViewTiers.refinement(zoomTarget,zoomLimit);
        final boolean prepareZoomGroups = moreZoomDetail && coverage >= radius
                && x == lastSelectX && y == lastSelectY && z == lastSelectZ;
        final double nextZoomRefinement=LodZoomViewTiers.refinement(zoomTarget,zoomLimit*2);
        // The closest coarse cells make the largest slabs in a newly exposed view.
        final boolean nearFirst=surfaceNearFirst()
                || recoveringZoomDirection && zoomLimit == LodZoomViewTiers.FIRST_TIER;
        final TerrainHorizon skyline=new TerrainHorizon(horizon);
        final LodLongSet proofColumns=new LodLongSet(horizonColumns);
        long observedNativeRevision,proofBlockedSinceNanos;
        final LodLongSet splits=new LodLongSet(splitTiles),regions=new LodLongSet(),keys=new LodLongSet(Math.max(16,leaves.size()));
        final LodLongSet blocked=new LodLongSet();
        final LodLongSet previews=new LodLongSet();
        final List<LodTile> previewRequests=new ArrayList<>();
        final LodLongSet previousGeneration=generationLeaves,drawKeys=new LodLongSet(Math.max(16,drawTiles.size()));
        final LodLongMap<LodTile[]> zoomGroups = new LodLongMap<>();
        final LodLongSet zoomGroupParents = new LodLongSet(), zoomGroupChildren = new LodLongSet(), drawnZoomGroups = new LodLongSet();
        final List<LodTile> zoomChildren = new ArrayList<>();
        int incompleteZoomGroups;
        long coverageStamp=++nativeCoverageStampSequence;
        final long retainedStamp=++retainedDetailSequence;
        final List<LodTile> classified=new ArrayList<>();
        final BitSet classifiedCovered=new BitSet();
        final List<TileDemand> demands=new ArrayList<>(Math.max(16,leaves.size())),workInput=new ArrayList<>();
        final List<LodTile> sortedLeaves=new ArrayList<>(),sortedWork=new ArrayList<>(),sortedFocus=new ArrayList<>();
        final int[] levels=new int[MAX_LEVEL+1];
        final int top,size,minTx,maxTx,minTz,maxTz;
        final long[] stack=new long[128];
        final boolean[] previewAncestor=new boolean[128];
        int stackSize,phase,cursor;
        LodIncrementalSort<TileDemand> distanceSort,workSort;
        LodDrawSelection<LodTile> drawBuild;
        TLongIterator changedKeys,pruneSplits;
        long coverageNativeRevision=Long.MIN_VALUE;
        boolean allowNativeCoverage=true;
        boolean keysChanged;
        boolean frontierPending;
        double changedArea;
        SelectionBuild(long now,long nativeRevision){
            this.nativeRevision=nativeRevision;observedNativeRevision=nativeRevision;
            top=Math.max(9,Math.min(MAX_LEVEL,31-Integer.numberOfLeadingZeros(Math.max(1,Config.lodDistance-1))));
            size=tileSizeBlocks(top);store.maxLevel=top;
            minTx=(int)Math.floor((x-radius)/size);maxTx=(int)Math.floor((x+radius)/size);
            minTz=(int)Math.floor((z-radius)/size);maxTz=(int)Math.floor((z+radius)/size);
            for(int tx=maxTx;tx>=minTx;--tx)for(int tz=maxTz;tz>=minTz;--tz)stack[stackSize++]=tileKey(top,tx,tz);
        }
        void visitOne(long key,boolean hasPreview,long now){
            int level=keyLevel(key),tx=keyX(key),tz=keyZ(key),span=tileSizeBlocks(level);
            double distance=distToSquare(x,z,tx*(double)span,tz*(double)span,span);
            if(distance>radius)return;
            if(shouldSplit(level,tx,tz,distance,coveragePass,zoomRefinement)){
                LodTile parent=hasPreview?null:store.tiles.get(key);
                if(loadingPreview(parent)){previews.add(key);hasPreview=true;}
                for(int a=1;a>=0;--a)for(int b=1;b>=0;--b){
                    previewAncestor[stackSize]=hasPreview;stack[stackSize++]=tileKey(level-1,tx*2+a,tz*2+b);
                }
                return;
            }
            LodTile tile=store.getOrCreate(level,tx,tz,now);
            if(tile.known<CELL_COUNT)store.seedFromParent(tile,now);
            LodStore.Region region=store.regions.get(regionKeyOf(level,tx,tz));
            if(region!=null){region.lastUsedMs=now;regions.add(region.key);}
            double height=tile.height[136]>0?tile.height[136]:128;
            double focus=lens.focusDistance(tx*(double)span-x,tz*(double)span-z,span,y,height);
            demands.add(new TileDemand(tile,distance,focus,nearFirst));keys.add(key);++levels[level];
        }
        boolean covered(LodTile tile){
            if(tile.nativeCoverageStamp==coverageStamp)return tile.nativeCoverageValue;
            boolean covered=allowNativeCoverage&&!useFlatOverheadLod()&&tile.level<=3&&tile.waterCells==0&&withinRealFar(tile)&&fullyMasked(tile);
            tile.nativeCoverageStamp=coverageStamp;tile.nativeCoverageValue=covered;
            if(covered)classifiedCovered.set(classified.size());classified.add(tile);
            // Fallback parents may span slices too; keep their regions alive.
            touch(tile,System.currentTimeMillis());
            return covered;
        }
        boolean tierReady(LodTile tile){
            if(!blocked.contains(tile.key)&&(covered(tile)||coverageMeshReady(tile)
                    &&(tile.gpuVertexCount==0||drawKeys.contains(tile.key)||drawnZoomGroups.contains(tile.key))))return true;
            int span=tileSizeBlocks(tile.level);
            return skyline.matches(x,y,z)&&skyline.hidden(tile.tx*(double)span,tile.tz*(double)span,span,0,320);
        }
        void prepareZoomGroup(TileDemand demand, long now) {
            LodTile parent = demand.tile;
            if (parent.level == 0 || !Double.isFinite(demand.priority) || blocked.contains(parent.key)
                    || !coverageMeshReady(parent) || !drawTileKeys.contains(parent.key) && !zoomPromotionParents.contains(parent.key)) return;
            boolean full = incompleteZoomGroups >= MAX_PENDING_ZOOM_GROUPS;
            if (full && !zoomPromotionParents.contains(parent.key)) return;

            int span = tileSizeBlocks(parent.level);
            double dx = parent.tx * (double) span - x, dz = parent.tz * (double) span - z;
            if (skyline.matches(x, y, z) && skyline.hidden(dx + x, dz + z, span, 0, 320)) return;
            double vertical = altitudeGap();
            double detail = farQuality;
            if (vertical <= 2048 && demand.distance > 2048) {
                detail = LodLoadingPriority.horizonQuality(detail, lens.verticalSpanPixels(dx, dz, span, y) / nextZoomRefinement,
                        demand.distance, vertical);
            }
            double pixels = lens.horizontalPixelsPerBlock(dx, dz, span, y, Math.hypot(demand.distance, vertical));
            if (pixels * detail * (1 << parent.level) <= LodView.REFERENCE_FOCAL * nextZoomRefinement) return;

            int childLevel = parent.level - 1, childSpan = span / 2;
            LodTile[] children = new LodTile[4];
            int required = 0;
            boolean missing = false;
            for (int i = 0; i < children.length; ++i) {
                int tx = parent.tx * 2 + (i & 1), tz = parent.tz * 2 + (i >> 1);
                if (distToSquare(x, z, tx * (double) childSpan, tz * (double) childSpan, childSpan) > radius) continue;
                required |= 1 << i;
                LodTile child = store.get(childLevel, tx, tz);
                children[i] = child;
                missing |= child == null || !coverageMeshReady(child);
            }
            if (full && missing) return;
            if (missing) ++incompleteZoomGroups;
            for (int i = 0; i < children.length; ++i) {
                if ((required & (1 << i)) == 0) continue;
                LodTile child = children[i];
                if (child == null) child = children[i] = store.getOrCreate(childLevel, parent.tx * 2 + (i & 1), parent.tz * 2 + (i >> 1), now);
                if (child.known == 0) store.seedFromParent(child, now);
                keys.add(child.key);
                zoomGroupChildren.add(child.key);
                touch(child, now);
                if (!coverageMeshReady(child)) zoomChildren.add(child);
            }
            zoomGroups.put(parent.key, children);
            zoomGroupParents.add(parent.key);
        }

        boolean drawZoomGroup(long key) {
            LodTile[] children = zoomGroups.get(key);
            if (children == null) return false;
            for (LodTile child : children) if (child != null && !covered(child) && !coverageMeshReady(child)) return false;
            // Selection can yield between siblings. Keep every ready mesh for
            // this group resident until the whole publication commits.
            for (LodTile child : children) if (child != null) child.drawBuildMeshStamp = coverageStamp;
            drawnZoomGroups.add(key);
            return true;
        }
        void resetNativeCoverage(){
            phase=5;cursor=0;coverageNativeRevision=Long.MIN_VALUE;allowNativeCoverage=false;
            coverageStamp=++nativeCoverageStampSequence;classified.clear();classifiedCovered.clear();drawKeys.clear();
            keysChanged=false;changedArea=0;
        }
        void startDrawBuild(){
            previewRequests.clear();
            drawnZoomGroups.clear();
            boolean trackFog=Config.lodLoadingFog;
            drawBuild=new LodDrawSelection<>(x,z,radius,top,minTx,maxTx,minTz,maxTz,new LodDrawSelection.Access<>(){
                public LodTile get(int level,int tx,int tz){return store.tiles.get(tileKey(level,tx,tz));}
                public boolean split(int level,int tx,int tz){
                    long key=tileKey(level,tx,tz);
                    return (zoomGroupChildren.isEmpty() || !zoomGroupChildren.contains(key))
                            && (splits.contains(key) || !zoomGroupParents.isEmpty() && drawZoomGroup(key));
                }
                public boolean ready(LodTile tile){
                    return covered(tile)||(!zoomGroupChildren.isEmpty() && zoomGroupChildren.contains(tile.key)
                            ? coverageMeshReady(tile) : detailReady(tile));
                }
                public boolean drawable(LodTile tile){
                    if(covered(tile)||tile.gpuVertexCount<=0)return false;
                    tile.drawBuildMeshStamp=coverageStamp;
                    return true;
                }
                public boolean provisional(LodTile tile){return false;}
                public boolean mostlyKnown(LodTile tile){return tile.known>=CELL_COUNT/2;}
                public void touch(LodTile tile){LodManager.this.touch(tile,System.currentTimeMillis());}
                public boolean partialCoverage(){return true;}
                public boolean cachedChildren(){return true;}
                public void requestFallback(LodTile tile){if(previews.contains(tile.key))previewRequests.add(tile);}
                public boolean trackLoadingFog(){return trackFog;}
                public boolean visibleHole(int level,int tx,int tz){
                    int span=tileSizeBlocks(level);
                    double minX=tx*(double)span,minZ=tz*(double)span;
                    return lens.visible(minX-x,minZ-z,span,y)
                            &&!(skyline.matches(x,y,z)&&skyline.hidden(minX,minZ,span,0,320));
                }
            });
        }
        void step(long deadline){
            long now=System.currentTimeMillis();
            while(System.nanoTime()<deadline){
                if(phase==0){
                    if(stackSize>0){int at=--stackSize;visitOne(stack[at],previewAncestor[at],now);continue;}
                    distanceSort=new LodIncrementalSort<>(demands,(a,b)->Double.compare(a.distance,b.distance));phase=1;
                }else if(phase==1){
                    if(!distanceSort.step(deadline))return;phase=2;cursor=0;
                }else if(phase==2){
                    if(cursor<distanceSort.size()){workInput.add(distanceSort.get(cursor++));continue;}
                    workSort=new LodIncrementalSort<>(workInput,(a,b)->Double.compare(a.priority,b.priority));phase=3;
                }else if(phase==3){
                    if(!workSort.step(deadline))return;phase=4;cursor=0;
                }else if(phase==4){
                    if(cursor<distanceSort.size()){
                        sortedLeaves.add(distanceSort.get(cursor).tile);TileDemand demand=workSort.get(cursor++);
                        sortedWork.add(demand.tile);if(demand.focus)sortedFocus.add(demand.tile);
                        if (prepareZoomGroups) prepareZoomGroup(demand, now);
                        continue;
                    }
                    phase=5;cursor=0;
                }else if(phase==5){
                    if(allowNativeCoverage&&coverageNativeRevision==Long.MIN_VALUE){
                        allowNativeCoverage=((LodHooks.RenderView)Minecraft.getMinecraft().renderGlobal).claritas$occlusionReady();
                        if(allowNativeCoverage)coverageNativeRevision=LodHooks.terrainRevision+LodHooks.clientDataRevision;
                    }
                    if(cursor<sortedLeaves.size()){covered(sortedLeaves.get(cursor++));continue;}
                    startDrawBuild();phase=6;
                }else if(phase==6){
                    if(!drawBuild.step(deadline))return;phase=7;cursor=0;
                }else if(phase==7){
                    if(cursor<drawBuild.draws.size()){drawKeys.add(drawBuild.draws.get(cursor++).key);continue;}
                    changedKeys=keys.iterator();phase=8;
                }else if(phase==8||phase==9){
                    if(changedKeys.hasNext()){
                        long key=changedKeys.next();
                        if(!(phase==8?previousGeneration:keys).contains(key)){
                            keysChanged=true;double size=tileSizeBlocks(keyLevel(key));changedArea+=size*size;
                        }
                        continue;
                    }
                    if(phase==8){changedKeys=previousGeneration.iterator();phase=9;}
                    else {pruneSplits=splits.iterator();phase=10;}
                }else if(phase==10){
                    if(pruneSplits.hasNext()){
                        long key=pruneSplits.next();int size=tileSizeBlocks(keyLevel(key));
                        if(distToSquare(x,z,keyX(key)*(double)size,keyZ(key)*(double)size,size)>radius)pruneSplits.remove();
                        continue;
                    }
                    phase=11;return;
                }else return;
            }
        }
    }

    private void stepSelectionBuild(long deadline,boolean mayCommit){
        SelectionBuild build=selectionBuild;if(build==null)return;
        if(build.skyline.matches(build.x,build.y,build.z)&&build.policyRevision!=horizonPolicyRevision){
            ++selectionPolicyCancellations;
            selectionBuild=null;selectionDirty=true;return;
        }
        long currentNativeRevision=LodHooks.terrainRevision+LodHooks.clientDataRevision;
        if(build.observedNativeRevision!=currentNativeRevision){build.observedNativeRevision=currentNativeRevision;++selectionNativeChangesRetained;}
        if(build.coverageNativeRevision!=Long.MIN_VALUE&&build.coverageNativeRevision!=LodHooks.terrainRevision+LodHooks.clientDataRevision){
            // A native rebuild during a yielded draw pass invalidates its coverage
            // decisions. Keep the published list, and repeat only the draw pass.
            build.resetNativeCoverage();
        }
        long start=System.nanoTime();boolean committed=false;
        double oldX=camX,oldY=camY,oldZ=camZ,oldQ=selectionQuality,oldFar=selectionFarQuality,oldOne=nearOne,oldTwo=nearTwo,oldFour=nearFour;
        LodView oldView=view;TerrainHorizon oldHorizon=horizon;LodLongSet oldSplits=splitTiles,oldRegions=activeRegions,oldBlocked=blockedRefinement,oldLoading=loadingMeshTiles;
        long oldRetainedStamp=retainedDetailStamp;retainedDetailStamp=build.retainedStamp;
        boolean oldFrontier=refinementFrontierPending;refinementFrontierPending=build.frontierPending;
        camX=build.x;camY=build.y;camZ=build.z;view=build.lens;horizon=build.skyline;splitTiles=build.splits;activeRegions=build.regions;blockedRefinement=build.blocked;
        loadingMeshTiles=build.previews;
        selectionQuality=build.quality;selectionFarQuality=build.farQuality;nearOne=build.one;nearTwo=build.two;nearFour=build.four;
        try{
            build.step(deadline);
            boolean proofsReady=build.phase!=11||!mayCommit||!build.skyline.matches(build.x,build.y,build.z)
                    ||nativeProofsReady(build.proofColumns,(LodHooks.RenderView)Minecraft.getMinecraft().renderGlobal);
            if(build.phase==11&&!proofsReady){
                ++selectionProofWaitFrames;
                if(build.proofBlockedSinceNanos==0)build.proofBlockedSinceNanos=System.nanoTime();
                else if(System.nanoTime()-build.proofBlockedSinceNanos>100_000_000L){selectionBuild=null;selectionDirty=true;return;}
            }else if(mayCommit)build.proofBlockedSinceNanos=0;
            if(build.phase==11&&mayCommit&&proofsReady&&System.nanoTime()<deadline-250_000L){
                boolean coverageComplete=loadingCoverage&&build.coveragePass
                        &&oldX==build.x&&oldY==build.y&&oldZ==build.z;
                boolean anyVisible=false;
                boolean advanceZoom=build.moreZoomDetail&&build.zoomLimit==zoomDetailLimit&&!loadingCoverage
                        &&build.viewRevision==oldView.revision();
                for(TileDemand demand:build.demands){
                    LodTile tile=demand.tile;tile.selectionDistance=demand.distance;tile.workPriority=demand.priority;tile.focus=demand.focus;
                    if(coverageComplete&&!build.radialCoverage&&Double.isFinite(demand.priority)){
                        anyVisible=true;
                        if(!build.covered(tile)&&(build.blocked.contains(tile.key)||!coverageMeshReady(tile)))coverageComplete=false;
                    }
                    if(advanceZoom&&Double.isFinite(demand.priority)&&!build.tierReady(tile))advanceZoom=false;
                }
                for(int i=0;i<build.classified.size();++i)build.classified.get(i).covered=build.classifiedCovered.get(i);
                leaves=build.sortedLeaves;
                workLeaves=build.radialCoverage?build.sortedLeaves:build.sortedWork;
                focusLeaves=build.sortedFocus;
                System.arraycopy(build.levels,0,statLeavesPerLevel,0,statLeavesPerLevel.length);
                if(build.keysChanged){
                    progressivePass=0;++selectionRevisions;
                    if(!build.previousGeneration.isEmpty())selectionChangedArea+=build.changedArea;
                }
                generationLeaves=build.keys;
                publishDrawSelection(build.drawBuild.draws,build.drawKeys,build.drawBuild.fallbackMasks);
                zoomPromotionWork = build.zoomChildren;
                zoomPromotionParents = build.zoomGroupParents;
                promoteFinalZoomGroups = build.moreZoomDetail && build.zoomTarget <= build.zoomLimit*2;
                visibleZoomGroups = build.drawnZoomGroups.size();
                pendingZoomGroups = build.incompleteZoomGroups;
                if (firstFinalZoomGroupSeconds < 0 && promoteFinalZoomGroups && visibleZoomGroups > 0) {
                    firstFinalZoomGroupSeconds = (System.nanoTime() - createdNanos) / 1e9;
                }
                build.previewRequests.addAll(zoomPromotionWork);
                loadingPreviewWork=build.previewRequests;
                coverage=(float)build.drawBuild.coverage;
                visibleFogCoverage=(float)build.drawBuild.visibleCoverage;
                clientSamples.removeIf(key->Math.abs((long)chunkKeyX(key)*16-camX)>build.radius+512
                        ||Math.abs((long)chunkKeyZ(key)*16-camZ)>build.radius+512);
                clientSurfaceBottom.retainKeys(clientSamples);
                clientSampleCache.retainKeys(clientSamples);
                lastSelectMs=System.currentTimeMillis();lastSelectX=build.x;lastSelectY=build.y;lastSelectZ=build.z;
                selectedViewRevision=build.viewRevision;selectedTerrainRevision=build.nativeRevision;
                selectedOwnershipRevision=build.ownershipRevision;selectedHorizonPolicyRevision=build.policyRevision;selectedNativeCoverageRevision=build.coverageRevision;selectedDrawPromotionRevision=build.promotionRevision;
                selectedLoadingCoverage=build.coveragePass;
                selectedZoomDetailLimit=build.zoomLimit;
                selectedZoomDetailCapped=build.moreZoomDetail;
                selectedZoomed=build.lens.magnification()>1.05;
                // Every visible tile in this tier is drawable before the
                // lens can demand another doubling of terrain resolution.
                if(advanceZoom)zoomDetailLimit*=2;
                if(coverageComplete&&(build.radialCoverage?build.drawBuild.coverage>=build.radius:
                        anyVisible&&build.viewRevision==oldView.revision()))completeLoadingCoverage();
                ++selectionPasses;wakeMeshRequests();selectionBuild=null;committed=true;
            }
        }finally{
            build.frontierPending=refinementFrontierPending;
            camX=oldX;camY=oldY;camZ=oldZ;view=oldView;horizon=oldHorizon;
            retainedDetailStamp=oldRetainedStamp;
            if(!committed){refinementFrontierPending=oldFrontier;splitTiles=oldSplits;activeRegions=oldRegions;blockedRefinement=oldBlocked;loadingMeshTiles=oldLoading;selectionQuality=oldQ;selectionFarQuality=oldFar;nearOne=oldOne;nearTwo=oldTwo;nearFour=oldFour;}
            ++selectionSlices;maxSelectionMicros=Math.max(maxSelectionMicros,(System.nanoTime()-start)/1000d);
        }
    }

    private void completeLoadingCoverage(){
        loadingCoverage=false;selectionDirty=true;
        if(initialCoverageSeconds<0){
            initialCoverageSeconds=(System.nanoTime()-createdNanos)/1e9;
            String area=radialSeedCoverage()?"radial":"visible";
            System.out.println("[Neodymium LOD] Initial useful "+area+" coverage prepared in "+initialCoverageSeconds+" seconds; final refinement continues.");
        }
    }

    private void publishDrawSelection(List<LodTile> next,LodLongSet keys,IdentityHashMap<LodTile,Integer> masks){
        boolean listChanged=next.size()!=drawTiles.size();
        boolean maskChanged=false;
        for(int i=0;i<next.size();++i){
            LodTile tile=next.get(i);
            if(!listChanged&&tile!=drawTiles.get(i))listChanged=true;
            int mask=masks.getOrDefault(tile,LodDrawSelection.FULL_DRAW_MASK);
            if(tile.drawCoverageMask!=mask){
                tile.drawCoverageMask=mask;
                ++drawMaskRevision;
                maskChanged=true;
            }
        }
        if(listChanged){
            drawTiles=next;
            drawTileKeys=keys;
        }
        if(listChanged||maskChanged){
            ++drawTilesRevision;
            maskRevision=Long.MIN_VALUE;
        }else ++drawListReuses;
    }

    private boolean nativeProofsReady(LodLongSet columns,LodHooks.RenderView nativeView){
        nativeView.claritas$beginOcclusionBatch();
        try{
        for(TLongIterator it=columns.iterator();it.hasNext();){long key=it.next();int cx=chunkKeyX(key),cz=chunkKeyZ(key);
            HorizonProof proof=horizonProofs.get(key);
            if(proof==null||!masked(cx,cz)||!nativeProofReady(cx,cz,proof,nativeView))return false;
        }
        return true;
        }finally{nativeView.claritas$endOcclusionBatch();}
    }
    private void retireHorizonSources(LodLongSet nativePresent){
        int before=horizonProofs.size();horizonProofs.retainKeys(nativePresent);
        horizonProofsRetired+=before-horizonProofs.size();
    }
    private boolean nativeProofReady(int cx,int cz,HorizonProof proof,LodHooks.RenderView nativeView){
        int high=proof.maxTop();if(high<=proof.low)return false;
        // An entering face can lie anywhere between the eye and the solid
        // volume. Include the whole vertical ray band and camera tolerance;
        // the native gate adds the enclosing voxel/section neighbors.
        int low=(int)Math.floor(Math.min(proof.low,camY-.25));
        int top=(int)Math.ceil(Math.max(high,camY+.25));
        // A solid box may be buried in a larger hill. Its entering face can
        // occur before the box's neighboring columns, anywhere along this ray.
        // Bound every eye-to-volume segment, plus boundary-face neighbors.
        int minCx=Math.min(cx,(int)Math.floor((camX-.25)/16))-1;
        int maxCx=Math.max(cx,(int)Math.floor((camX+.25)/16))+1;
        int minCz=Math.min(cz,(int)Math.floor((camZ-.25)/16))-1;
        int maxCz=Math.max(cz,(int)Math.floor((camZ+.25)/16))+1;
        return nativeView.claritas$occlusionVolumeReady(minCx,maxCx,minCz,maxCz,low,top);
    }

    private boolean canCullHorizon(double eyeX,double eyeY,double eyeZ,LodHooks.RenderView nativeView){
        // Unrelated native uploads do not remove these occluders. Check the
        // actual ownership and adjacent rebuild/upload ring instead of requiring
        // every native section in the world to retain one global revision.
        return realFar>=horizonRealFar&&horizon.matches(eyeX,eyeY,eyeZ)
                &&nativeProofsReady(horizonColumns,nativeView);
    }

    private static boolean reusableHorizonProof(HorizonProof proof,Chunk chunk,long revision,int low){
        // This certifies scanned opaque voxels, independently of sampled colors
        // and height estimates. Block/packet hooks retire an opened volume.
        return proof!=null&&proof.chunk==chunk&&proof.revision==revision&&proof.low==low;
    }

    private double holeDist,visibleHoleDist;

    /** A tile can be drawn: it has a mesh of mostly exact data (or real chunks cover it). */
    private boolean ready(LodTile t) {
        if (t == null)
            return false;
        if (t.covered)
            return true;
        return detailReady(t);
    }

    private boolean detailReady(LodTile t){
        return t.hasMesh()&&t.meshedVersion>=0&&t.meshGood&&t.meshComplete
                &&(!splitTiles.contains(t.key)&&!blockedRefinement.contains(t.key)
                ||loadingMeshTiles.contains(t.key)
                ||(t.retainedDetailStamp!=retainedDetailStamp||t.retainedDetailAllowed)
                &&(t.wasDrawn||drawTileKeys.contains(t.key)));
    }

    private boolean loadingPreview(LodTile tile){
        return tile!=null&&tile.isCompleteFor()&&tile.retainedDetailStamp==retainedDetailStamp&&tile.loadingDetailAllowed;
    }

    private static boolean coverageMeshReady(LodTile tile){
        return tile.isCompleteFor()&&tile.hasMesh()&&tile.meshedVersion>=0&&tile.meshGood&&tile.meshComplete;
    }

    private void requestLoadingPreview(LodTile tile){
        if(tile!=null&&loadingMeshTiles.contains(tile.key))loadingPreviewWork.add(tile);
    }

    private void touch(LodTile t, long now) {
        t.lastUsedMs = now;
        LodStore.Region r = store.regions.get(regionKeyOf(t.level, t.tx, t.tz));
        if (r != null){
            r.lastUsedMs = now;
            activeRegions.add(r.key);
        }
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
        // visit already classified this node for the current selection. Reuse
        // that decision instead of repeating projection derivatives for every
        // node while rebuilding the drawable fallback tree.
        boolean split = level > 0 && splitTiles.contains(tileKey(level,tx,tz));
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
                // Prefer absent terrain to a giant provisional slab.
                holeDist = Math.min(holeDist, d);
                double minX=tx*(double)size,minZ=tz*(double)size;
                if(Config.lodLoadingFog&&d<visibleHoleDist&&view.visible(minX-camX,minZ-camZ,size,camY)
                        &&!(horizon.matches(camX,camY,camZ)&&horizon.hidden(minX,minZ,size,0,320)))visibleHoleDist=d;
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
        requestLoadingPreview(t);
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
        visit(level,tx,tz,maxDist,now,false);
    }
    private void visit(int level,int tx,int tz,double maxDist,long now,boolean hasPreview){
        int size = tileSizeBlocks(level);
        double d = distToSquare(camX, camZ, (double) tx * size, (double) tz * size, size);
        if (d > maxDist)
            return;
        if (shouldSplit(level,tx,tz,d)) {
            LodTile parent=hasPreview?null:store.tiles.get(tileKey(level,tx,tz));
            if(loadingPreview(parent)){loadingMeshTiles.add(parent.key);hasPreview=true;}
            for (int a = 0; a < 2; a++)
                for (int b = 0; b < 2; b++)
                    visit(level - 1, tx * 2 + a, tz * 2 + b, maxDist, now,hasPreview);
            return;
        }
        LodTile t = store.getOrCreate(level, tx, tz, now);
        t.selectionDistance=d;
        if(flatProfile!=null)flatProfile.seed(t);
        else if (t.known < CELL_COUNT)
            store.seedFromParent(t, now);
        LodStore.Region r = store.regions.get(regionKeyOf(level, tx, tz));
        if (r != null){
            r.lastUsedMs = now;
            activeRegions.add(r.key);
        }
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
        return shouldSplit(level,tx,tz,distance,loadingCoverage);
    }
    private boolean shouldSplit(int level,int tx,int tz,double distance,boolean coveragePass) {
        return shouldSplit(level,tx,tz,distance,coveragePass,1);
    }
    private boolean shouldSplit(int level,int tx,int tz,double distance,boolean coveragePass,double zoomRefinement) {
        if(level==0)return false;
        int size=tileSizeBlocks(level);
        double dx=Math.max(0,Math.max(tx*(double)size-camX,camX-(tx+1d)*size));
        double dz=Math.max(0,Math.max(tz*(double)size-camZ,camZ-(tz+1d)*size));
        double edge=Math.max(dx,dz);
        // Quality buys nearby geometry first. Separate one-, two- and four-block
        // stages keep the first reduction away from the native handoff.
        double vertical=altitudeGap();
        double bandDistance=Math.sqrt(edge*edge+vertical*vertical);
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
        double range=Math.hypot(distance,vertical);
        if(coveragePass&&radialSeedCoverage()){
            // Seed a useful unzoomed surface everywhere before spending work on
            // the current view. A turn or optical zoom has no effect on this tier.
            boolean split=splitRadialCoverage(level,bandDistance,range);
            blockedRefinement.remove(key);
            LodTile parent=store.tiles.get(key);
            if(parent!=null){
                parent.retainedDetailStamp=retainedDetailStamp;
                parent.retainedDetailAllowed=view.retainedCellPixels(level,range)<=16;
                parent.loadingDetailAllowed=false;
            }
            if(split)splitTiles.add(key);else splitTiles.remove(key);
            return split;
        }
        // A dead band retains the selected level under small camera movements. Height is
        // measured against a stable world envelope, not a changing provisional mesh.
        // Higher presets extend fine cells, rather than multiplying every far
        // threshold by the same large factor. Distant quality still progresses.
        boolean inView=view.visible(tx*(double)size-camX,tz*(double)size-camZ,size,camY);
        // Opaque ray coverage is independent of camera direction. Keep the full
        // world envelope conservative, including when suppressing background work.
        boolean hidden=horizon.matches(camX,camY,camZ)&&horizon.hidden(tx*(double)size,tz*(double)size,size,0,320);
        if(hidden){splitTiles.remove(key);return false;}
        double detail=flatDetail?Math.max(selectionFarQuality,selectionQuality*2):selectionFarQuality;
        if(inView&&!flatDetail&&!coveragePass&&vertical<=2048&&distance>2048)detail=LodLoadingPriority.horizonQuality(detail,
                view.verticalSpanPixels(tx*(double)size-camX,tz*(double)size-camZ,size,camY)/zoomRefinement,distance,vertical);
        if(!inView)detail=Math.min(32,detail*.25);
        boolean alreadySplit=splitTiles.contains(key);
        double threshold=detail*(1<<level)*(alreadySplit?1.10:1.0);
        double projectedRange=inView?LodView.REFERENCE_FOCAL*zoomRefinement/Math.max(1e-12,
                view.horizontalPixelsPerBlock(tx*(double)size-camX,tz*(double)size-camZ,size,camY,range)):range;
        LodTile parent=store.tiles.get(key);
        if(parent!=null){
            // Reuse selection's projection: an old satellite cell must not become
            // a screen-filling slab after descent/zoom or hide ready descendants.
            // Unvisited cached descendants are finer than the selected ancestor.
            parent.retainedDetailStamp=retainedDetailStamp;
            // Guard coarse geometry after physical approach. Turning or changing
            // the lens alone leaves previously drawable terrain eligible.
            parent.retainedDetailAllowed=view.retainedCellPixels(level,range)<=16;
            // First-use coverage remains stricter: exact terrain outside the
            // nearby band, with cells at most eight projected pixels wide.
            parent.loadingDetailAllowed=inView&&bandDistance>=nearFour
                    &&projectedRange>=LodView.REFERENCE_FOCAL*(1<<level)/8;
        }
        // Use the same coarse tier and close handoff band that already cover
        // every orientation. The wider quality bands follow the current view.
        boolean radialBackground=!inView&&radialSeedCoverage();
        boolean prepareTurn=!inView&&!coveragePass&&flatProfile==null && (radialBackground
                ? splitRadialCoverage(level,bandDistance,range)
                : camY>=65536&&view.scale()<=4
                    &&view.turnCellPixels(level,Math.hypot(distance,camY-320))>COVERAGE_TARGET_CELL_PIXELS);
        boolean split=prepareTurn || !radialBackground&&(near || projectedRange<threshold);
        blockedRefinement.remove(key);
        if(split&&SLICED_SELECTION&&flatProfile==null&&!alreadySplit&&!prepareTurn&&!(coveragePass&&inView)&&(range>192||size>256)){
            // Establish exact parent data before expanding children. A parent
            // too coarse to show must not delay the initial useful-size visible
            // tiles. That pass already bounds screen-space error; its leaves
            // can be generated directly, without successive discarded ancestors.
            // A staged zoom with a published radial footprint can also fill
            // its bounded tier directly. The unchanged position still has the
            // previous draw list available as fallback until this tier is ready.
            boolean retainedZoomCoverage=zoomRefinement>1&&inView&&radialSeedCoverage()
                    &&camX==lastSelectX&&camY==lastSelectY&&camZ==lastSelectZ&&coverage>=LodSettings.radius();
            // Being inside a huge tile does not make its far quadrants nearby.
            // Only small tiles may bypass the frontier at the native handoff.
            if(!retainedZoomCoverage&&(parent==null||!parent.isCompleteFor())){
                refinementFrontierPending=true;split=false;blockedRefinement.add(key);
            }
        }
        if(split)splitTiles.add(key);else splitTiles.remove(key);
        return split;
    }

    private boolean splitRadialCoverage(int level,double bandDistance,double range) {
        return bandDistance<128||view.retainedCellPixels(level,range)>COVERAGE_TARGET_CELL_PIXELS;
    }
    private double altitudeGap(){return Math.max(0,Math.max(camY-256,-camY));}
    private boolean surfaceNearFirst(){return flatProfile==null&&LodLoadingPriority.nearFirst(altitudeGap(),LodZoom.magnification());}

    private void buildHorizon() {
        TerrainHorizon previous=horizon;horizon=spareHorizon;boolean completed=false;
        try{rebuildHorizon();completed=true;}
        finally{
            TerrainHorizon built=horizon;
            if(!completed||previous.equivalent(built)){horizon=previous;spareHorizon=built;}
            else {horizon=built;spareHorizon=previous;}
        }
    }
    private void rebuildHorizon() {
        horizon.reset(camX,camY,camZ);
        horizonColumns.clear();
        horizonNeedsRetry=false;
        horizonBlockedNativeColumns=0;
        if(camY>=320 || Boolean.getBoolean("neodymium.lod.disableHorizon"))return;
        if(realFar==Float.MAX_VALUE||realFar<=0){horizonNeedsRetry=true;return;}
        LodHooks.RenderView nativeView=(LodHooks.RenderView)Minecraft.getMinecraft().renderGlobal;
        horizonNativeRevision=LodHooks.terrainRevision+LodHooks.clientDataRevision;
        horizonRealFar=realFar;
        int proofs=0;long proofDeadline=System.nanoTime()+350_000L;
        horizonProofs.retainKeys(clientSamples);
        nativeView.claritas$beginOcclusionBatch();
        try{
        // Only client columns can prove native occlusion. Scanning the complete
        // fine-tile store also visited tens of thousands of unrelated seed tiles.
        for(TLongIterator client=clientSamples.iterator();client.hasNext();) {
            long key=client.next();
            int cx=chunkKeyX(key),cz=chunkKeyZ(key);
            if(!masked(cx,cz))continue;
            LodTile tile=store.tiles.get(tileKey(0,cx,cz));
            if(tile==null||tile.known!=CELL_COUNT||tile.waterCells!=0)continue;
            Chunk chunk=world.getChunkFromChunkCoords(cx,cz);
            if(chunk==null||chunk.isEmpty())continue;
            int low=Math.max(0,(int)Math.floor(camY)-8);
            long revision=LodHooks.version(chunk);
            HorizonProof proof=horizonProofs.get(key);
            if(!reusableHorizonProof(proof,chunk,revision,low)) {
                // Finish at most one chunk after the time allowance is spent;
                // all subpatches together visit at most one chunk's voxel volume.
                if(proofs>=4||proofs>0&&System.nanoTime()>=proofDeadline){horizonNeedsRetry=true;continue;}
                ++proofs;
                int[] tops=LodSolidPatches.prove(tile.ground,tile.height,low,(x,y,z)->{
                    int id=chunk.getBlockID(x,y,z);
                    return id>0&&Block.blocksList[id]!=null&&Block.blocksList[id].isOpaqueCube();
                });
                proof=new HorizonProof(chunk,revision,tile.dataVersion,low,tops);horizonProofs.put(key,proof);
            }
            int high=proof.maxTop();if(high<=proof.low)continue;
            if(!nativeProofReady(cx,cz,proof,nativeView)){
                ++horizonBlockedNativeColumns;horizonNeedsRetry=true;continue;
            }
            for(int patch=0;patch<LodSolidPatches.COUNT;++patch){
                int patchHigh=proof.tops[patch];if(patchHigh<=proof.low)continue;
                int size=LodSolidPatches.SIZE;
                double x0=cx*16d+(patch%LodSolidPatches.ACROSS)*size,z0=cz*16d+(patch/LodSolidPatches.ACROSS)*size;
                // Native geometry outside its own clipping plane cannot serve
                // as an occluder for the much farther LOD projection. A sphere
                // inside the native far plane is conservative for every view.
                double dx=Math.max(Math.abs(x0-camX),Math.abs(x0+size-camX));
                double dz=Math.max(Math.abs(z0-camZ),Math.abs(z0+size-camZ));
                double dy=Math.max(Math.abs(proof.low-camY),Math.abs(patchHigh-camY));
                if(dx*dx+dy*dy+dz*dz<(double)realFar*realFar){horizon.add(x0,z0,size,proof.low,patchHigh);horizonColumns.add(key);}
            }
        }
        }finally{nativeView.claritas$endOcclusionBatch();}
    }
    private boolean useFlatOverheadLod(){
        // At less than roughly a quarter pixel per block native geometry adds
        // shimmer and startup rebuilds. The mask still waits for drawable LOD
        // coverage per column; zoom restores native geometry as it resolves.
        return flatProfile!=null && camY>3072 || altitudeGap()>Math.max(1536,1536*view.scale());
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
        if(now-lastRefillMs<8)return;
        if(mainQueue.size()>512)return; // bound CPU-sample backlog as well as generation/I/O
        lastRefillMs=now;

        requested.valueCollection().removeIf(v -> v >= 0 ? now - v > 60_000 : now > -v);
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

        int[] budget = {MAX_IO_OUTSTANDING - ioOutstanding.get(), highAltitude()?4:16};
        boolean genFull = LodGenerator.queued.get() >= generationQueueLimit();
        if(selectedLoadingCoverage&&radialSeedCoverage()){
            // Finish the closest tiles before distributing samples across later
            // rings. A complete sample grid can mesh immediately.
            for(LodTile tile:leaves){
                if(budget[0]<=0||genFull)break;
                requestTileData(tile,4,now,budget,false,true,false,0);
            }
            return;
        }
        if(!genFull){
            requestVisibleZoomData(now,budget);
            if(budget[0]<=0)return;
        }
        // Complete nearby columns first, reserving at least a quarter of each
        // refill for the original progressive background pass. A large far world
        // cannot starve the first view, nor can a busy near band starve the horizon.
        int reserve=(budget[0]+3)/4;
        if(surfaceNearFirst()){
            double radius=LodSettings.radius();
            double nearRadius=Math.min(2048,radius*.5);
            double outwardLimit=initialCoverageSeconds<0?Math.min(radius,384):radius;
            double outwardRadius=Math.min(outwardLimit,coverage+Math.min(256,nearRadius));
            int outwardQuota=canGenerate&&Config.lodGenerate&&coverage<outwardRadius
                    ?Math.min(8,Math.max(0,budget[0]-reserve)/16):0;
            requestNearbyData(now,budget,genFull,reserve+outwardQuota,nearRadius,true);
            if(outwardQuota>0){
                // Keep the initial local ring small and cap actual admissions,
                // including when the foreground has no nearby requests left.
                int before=budget[0];
                requestNearbyData(now,budget,genFull,Math.max(reserve,before-outwardQuota),outwardRadius,false);
                outwardCoverageRequests+=before-budget[0];
            }
        }else requestDataPasses(now,budget,genFull,true,false,reserve,-1);
        if(budget[0]>0&&!genFull){
            int coarsest=-1;
            for(LodTile tile:workLeaves)if(Double.isFinite(tile.workPriority)&&!tile.covered&&!tile.isCompleteFor())coarsest=Math.max(coarsest,tile.level);
            if(coarsest>=0)requestDataPasses(now,budget,genFull,false,false,budget[0]-Math.max(1,budget[0]/4),coarsest);
        }
        if(LodZoom.magnification()>1.05)requestDataPasses(now,budget,genFull,false,true,Math.max(1,budget[0]/4),-1);
        requestDataPasses(now,budget,genFull,false,false,0,-1);
    }

    private void requestVisibleZoomData(long now,int[] budget){
        if(!selectedZoomed||!radialSeedCoverage())return;
        if (!zoomPromotionWork.isEmpty() && budget[0] > 0) {
            // Give the first useful tiers most of the bandwidth. Allow more
            // early group work when it goes directly into the requested tier.
            int before = budget[0], share = promoteFinalZoomGroups ? 4 : 16;
            int reserve = before - Math.max(1, before / share);
            for (LodTile tile : zoomPromotionWork) {
                if (budget[0] <= reserve) break;
                requestTileData(tile, 4, now, budget, false, false, true, reserve);
            }
            zoomPromotionRequests += before - budget[0];
        }
        // Finish visible tiles in projected priority order, including at the
        // final tier. Published radial terrain remains the fallback. Offscreen
        // requests can use the slots left while visible data is in flight.
        int before=budget[0];
        for(LodTile tile:workLeaves){
            if(budget[0]<=0||!Double.isFinite(tile.workPriority))break;
            requestTileData(tile,4,now,budget,false,false,true,0);
        }
        if(!selectedZoomDetailCapped)finalZoomTileRequests+=before-budget[0];
    }

    private void requestNearbyData(long now,int[] budget,boolean genFull,int reserve,double radius,boolean visible){
        if(genFull||budget[0]<=reserve)return;
        for(LodTile tile:leaves){
            if(tile.selectionDistance>radius)return;
            if(tile.covered||tile.isCompleteFor()||Double.isFinite(tile.workPriority)!=visible)continue;
            // Fill the candidate tile before distributing samples over another grid.
            for(int pass=0;pass<=4;++pass){
                if(budget[0]<=reserve)return;
                requestTileData(tile,pass,now,budget,false,true,false,reserve);
            }
        }
    }

    private void requestDataPasses(long now,int[] budget,boolean genFull,boolean near,boolean focus,int reserve,int levelFilter){
        double nearRadius=Math.min(384,Config.lodDistance*8d);
        for (int pass = near||focus||levelFilter>=0?0:progressivePass; pass <= 4; pass++) {
            for (LodTile t : near?leaves:focus?focusLeaves:workLeaves) {
                // Native packets already enqueue authoritative client snapshots. Do not
                // scan millions of unavailable grid cells after the I/O budget is spent.
                if (budget[0] <= reserve || genFull)
                    return;
                // workLeaves is sorted with visible demand first. Defer entirely
                // off-view seed work until the initial visible terrain is present;
                // the near/coarsest reserves still share the visible horizon.
                if(loadingCoverage&&!near&&!focus&&!Double.isFinite(t.workPriority))break;
                if(levelFilter>=0&&(t.level!=levelFilter||!Double.isFinite(t.workPriority)))continue;
                double dist=t.selectionDistance;
                if(near && dist>nearRadius)break; // leaves already sorted once per selection
                requestTileData(t,pass,now,budget,genFull,near,focus,reserve);
            }
            if(!near&&!focus&&levelFilter<0)progressivePass=Math.min(4,pass+1);
        }
    }

    private void requestTileData(LodTile t,int pass,long now,int[] budget,boolean genFull,boolean near,boolean focus,int reserve){
        if(t.covered||t.isCompleteFor())return;
        LodStore.Region r=store.regions.get(regionKeyOf(t.level,t.tx,t.tz));
        if(r==null||r.state!=LodStore.REGION_LOADED)return;
        int level=t.level,grid=level<=4?1<<level:CELLS;
        int lastPass=Integer.numberOfTrailingZeros(grid);
        if(pass>lastPass&&pass<4)return;
        int effectivePass=Math.min(pass,lastPass),stride=grid>>effectivePass;
        for(int b=0;b<grid;b+=stride)for(int a=0;a<grid;a+=stride){
            if(budget[0]<=reserve||genFull)return;
            if(effectivePass>0&&effectivePass<lastPass&&a%(stride*2)==0&&b%(stride*2)==0)continue;
            int cx,cz;
            if(level<=4){
                int n=16>>level;
                if(!cellsInexact(t,a*n,b*n,n))continue;
                cx=(t.tx<<level)+a;cz=(t.tz<<level)+b;
            }else{
                if((t.flags[b*CELLS+a]&LodTile.CENTER)!=0)continue;
                cx=coarseSampleChunk(level,t.tx,a);cz=coarseSampleChunk(level,t.tz,b);
            }
            int before=budget[0];
            request(cx,cz,(near?0:focus?1_000_000L:5_000_000L)+pass*1_000_000L+(long)Math.min(999_999,t.workPriority),budget,genFull);
            if(before!=budget[0]){if(near)++nearPriorityRequests;else ++backgroundRequests;}
        }
    }

    private void request(int cx, int cz, long priority, int[] budget, boolean genFull) {
        long key = chunkKey(cx, cz);
        LodSample authoritative=clientSampleCache.get(key);
        if(authoritative!=null&&!dirtyClientChunks.contains(key)){
            // A region may be evicted while its newer client-data marker remains.
            // Replay that immutable snapshot instead of reading and rejecting the
            // same older disk chunk indefinitely. Share the native snapshot quota.
            if(budget[1]>0){applySample(authoritative);--budget[1];++clientSampleReplays;}
            return;
        }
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
        long start=System.nanoTime();
        try{requestMeshesImpl(now);}finally{maxMeshRequestMicros=Math.max(maxMeshRequestMicros,(System.nanoTime()-start)/1000d);}
    }
    private void requestMeshesImpl(long now) {
        if (!gpuReady || !meshInputsNeedWork&&now<nextMeshWorkMs)
            return;
        meshInputsNeedWork=true;
        if(meshScanLeaves!=workLeaves||meshScanPreviews!=loadingPreviewWork){meshScanLeaves=workLeaves;meshScanPreviews=loadingPreviewWork;meshScanCursor=0;}
        if(meshScanCursor==0){meshScanRevision=meshWakeRevision;meshScanRetryAt=Long.MAX_VALUE;}
        long deadline=System.nanoTime()+1_000_000L;int scheduled=0,checked=0;
        while(meshScanCursor<workLeaves.size()+loadingPreviewWork.size()) {
            // Empty/ineligible prefixes used to ignore the deadline entirely.
            // Preserve the cursor across frames instead of rescanning them.
            if(scheduled>=4||((checked++&63)==0||scheduled>0)&&System.nanoTime()>=deadline)return;
            if (meshInFlight.get() >= MAX_MESH_OUTSTANDING)
                return;
            LodTile t=meshWorkTile(meshScanCursor++);
            if (t.covered || t.meshPending || t.meshInputVersion == t.meshedVersion || !t.isCompleteFor() || blockedRefinement.contains(t.key))
                continue;
            if (now - t.lastMeshBuildMs < MESH_REBUILD_MIN_MS){
                meshScanRetryAt=Math.min(meshScanRetryAt,t.lastMeshBuildMs+MESH_REBUILD_MIN_MS);
                continue;
            }
            LodStore.Region r = store.regions.get(regionKeyOf(t.level, t.tx, t.tz));
            if (r == null || r.state != LodStore.REGION_LOADED)
                continue;
            t.meshPending = true;
            t.lastMeshBuildMs = now;
            LodMesher.Heights heights=LodMesher.captureHeights(store,t);
            float[][] edges=heights.edges;
            if(flatProfile!=null){
                float surface=flatProfile.surfaceHeight();
                for(float[] edge:edges)
                    for(int i=0;i<edge.length;++i)
                        if(edge[i]<0)edge[i]=surface;
            }
            LodMesher.Input in = new LodMesher.Input(store,t,heights,anchorX,anchorZ,gpu.indexed(),flatProfile!=null,gpu.packedMaterials());
            meshInFlight.incrementAndGet();
            ++scheduled;
            try {
                meshExec.execute(new PTask(meshWorkPriority(t), seq.incrementAndGet(), () -> {
                    try {
                        meshResults.add(meshers.get().build(in));
                    } catch (Throwable failure) {
                        failure.printStackTrace();
                        mainQueue.add(() -> { ++statMeshFailures; LodTile failed=store.tiles.get(in.key); if(failed==t){failed.meshPending=false;wakeMeshRequests();} });
                        meshInFlight.decrementAndGet();
                    }
                }));
            } catch (RejectedExecutionException failure) {
                meshInFlight.decrementAndGet();
                t.meshPending=false;
                --meshScanCursor;
                throw failure;
            }
        }
        meshScanCursor=0;meshInputsNeedWork=meshWakeRevision!=meshScanRevision;nextMeshWorkMs=meshScanRetryAt;
    }

    /** Alternate useful distant coverage with final detail, keeping nearby work first. */
    private LodTile meshWorkTile(int cursor){
        int common=Math.min(workLeaves.size(),loadingPreviewWork.size());
        if(cursor<common*2)return (cursor&1)==0?workLeaves.get(cursor/2):loadingPreviewWork.get(cursor/2);
        return workLeaves.size()>common?workLeaves.get(cursor-common):loadingPreviewWork.get(cursor-common);
    }

    private long meshWorkPriority(LodTile tile){
        double priority=tileDistance(tile);
        if(loadingMeshTiles.contains(tile.key)){
            // Keep final detail physically near the player first. Above that
            // band, useful coverage precedes imperceptible distant refinement.
            double vertical=altitudeGap();
            priority=Math.min(priority,Math.sqrt(Math.max(0,nearFour*nearFour-vertical*vertical)));
        }
        return (long)priority;
    }

    private void processMeshResults() {
        if(System.nanoTime()<nextGpuUploadRetryNanos)return;
        long deadline = System.nanoTime() + Math.max(0,Math.min(3_000_000L,workLimit(4_500_000L)-frameWorkNanos));
        int bytes = 0;
        LodMesher.Result res;
        while (bytes < (LodLoading.turbo()?32:8) << 20 && System.nanoTime() < deadline && (res = meshResults.poll()) != null) {
            boolean requeued = false;
            try {
                LodTile t = store.tiles.get(res.key);
                if (t == null) continue;
                if (res.anchorX != anchorX || res.anchorZ != anchorZ || !neededMeshResult(t)) {
                    t.meshPending = false;
                    wakeMeshRequests();
                    continue;
                }
                if (reclaimBeforeUploadRetry) {
                    long reclaimDeadline = Math.min(deadline, System.nanoTime() + 500_000L);
                    gpu.reclaimInactiveMeshes(res.vertexCount, reclaimDeadline, this::gpuMeshPinned);
                    if (System.nanoTime() >= deadline) {
                        meshResults.add(res);
                        requeued = true;
                        break;
                    }
                    reclaimBeforeUploadRetry = false;
                }
                boolean completeBefore = t.hasMesh() && t.meshGood && t.meshComplete;
                boolean promoted = (generationLeaves.contains(t.key) || loadingMeshTiles.contains(t.key)) && !t.covered && !completeBefore;
                int previousVertices = t.gpuVertexCount;
                long previousBounds = t.meshBoundsRevision;
                if (!gpu.upload(t, res)) {
                    // Keep the finished result and the tile's pending flag. A full
                    // arena must not rebuild this identical mesh every frame.
                    meshResults.add(res);
                    requeued = true;
                    reclaimBeforeUploadRetry = true;
                    nextGpuUploadRetryNanos = System.nanoTime() + 50_000_000L;
                    break;
                }
                drawGeometryChanged(t,previousVertices,previousBounds);
                t.meshPending=false;
                selectionDirty=true;
                t.meshedVersion = res.version;
                t.meshGood = res.good;
                t.meshComplete = res.complete;
                // An incomplete mesh can cover a different subset of native columns
                // even when the published list and fallback quadrants stay identical.
                if((!completeBefore||!t.hasMesh()||!t.meshGood||!t.meshComplete)&&drawTileKeys.contains(t.key))
                    maskRevision=Long.MIN_VALUE;
                if(promoted&&t.meshGood&&t.meshComplete)++drawPromotionRevision;
                bytes += res.dataLength;
                if (t.meshedVersion != t.meshInputVersion) wakeMeshRequests();
            } finally {
                if (!requeued) {
                    res.releasePayload();
                    meshInFlight.decrementAndGet();
                }
            }
        }
    }

    /** Visibility depends on published geometry, independent of GPU addresses and staging. */
    void drawGeometryChanged(LodTile tile,int oldVertices,long oldBounds){
        if((tile.gpuVertexCount!=oldVertices || tile.gpuVertexCount>0&&tile.meshBoundsRevision!=oldBounds)
                &&drawTileKeys.contains(tile.key))++drawGeometryRevision;
    }

    private boolean neededMeshResult(LodTile tile){
        return !blockedRefinement.contains(tile.key)
                &&(generationLeaves.contains(tile.key)||drawTileKeys.contains(tile.key)||loadingMeshTiles.contains(tile.key));
    }

    private boolean gpuMeshPinned(LodTile tile){
        long key=tile.key;
        if(generationLeaves.contains(key)||drawTileKeys.contains(key)||loadingMeshTiles.contains(key))return true;
        SelectionBuild build=selectionBuild;
        return build!=null&&(build.keys.contains(key)||build.previews.contains(key)
                ||build.drawBuild!=null&&(tile.drawBuildMeshStamp==build.coverageStamp||build.drawBuild.hasPendingFallback(tile)));
    }

    private void evict(long now) {
        List<LodStore.Region> old = new ArrayList<>();
        for (LodStore.Region r : store.regions.valueCollection()) {
            if (r.state != LodStore.REGION_LOADED)
                continue;
            long last = r.lastUsedMs;
            for (LodTile t : r.tiles)
                last = Math.max(last, t.lastUsedMs);
            r.lastUsedMs = last;
            if (now - last > REGION_EVICT_MS && !activeRegions.contains(r.key) && (selectionBuild==null||!selectionBuild.regions.contains(r.key)) && !retainFlatDetails(r))
                old.add(r);
        }
        old.sort(Comparator.comparingLong(region->region.lastUsedMs));
        for (LodStore.Region r : old) {
            // Looking away is not travel. Keep useful in-range meshes available
            // for a turn back, unless unused CPU/GPU cache needs its headroom.
            // Recheck pressure after each region so one shortage cannot flush all
            // older terrain. The existing two-second eviction pass does the work.
            if(!outsideCacheRange(r)&&!retainedCachePressure())continue;
            selectionDirty=true;
            if(flatProfile!=null && r.level==0)for(LodTile t:r.tiles){
                long key=chunkKey(t.tx,t.tz);
                if(flatOverrides.contains(key)){
                    flatPending.add(key);
                    clientSamples.remove(key);
                }
            }
            saveRegion(r,true);
            store.removeRegion(r, t -> {
                ++evictedTiles;if(t.wasDrawn)++evictedPreviouslyDrawnTiles;
                if (gpuReady) {
                    int vertices=t.gpuVertexCount;
                    gpu.release(t);
                    drawGeometryChanged(t,vertices,t.meshBoundsRevision);
                }
            });
        }
    }

    private boolean outsideCacheRange(LodStore.Region region){
        int span=tileSizeBlocks(region.level)<<REGION_SHIFT;
        double x=region.rx*(double)span,z=region.rz*(double)span,radius=Config.lodDistance*16d;
        double dx=Math.max(0,Math.max(x-camX,camX-x-span)),dz=Math.max(0,Math.max(z-camZ,camZ-z-span));
        return dx*dx+dz*dz>radius*radius;
    }
    private boolean retainedCachePressure(){
        if(store.tiles.size()>retainedCacheTileLimit)return true;
        if(!gpuReady)return false;
        long headroom=Math.min(48L<<20,makamys.neodymium.renderer.GpuMemoryLedger.budgetBytes()/16);
        return makamys.neodymium.renderer.GpuMemoryLedger.availableBytes()<headroom
                &&gpu.capacityBytes()-gpu.usedBytes()<headroom;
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

    private void serviceLoadingWork() {
        if(selectionBuild!=null&&frameWorkNanos<workLimit(3_000_000L)){
            long start=System.nanoTime();stepSelectionBuild(start+Math.min(1_000_000L,workLimit(3_000_000L)-frameWorkNanos),frameWorkNanos<workLimit(1_000_000L));
            frameWorkNanos+=System.nanoTime()-start;
        }
        if(frameWorkNanos<workLimit(3_000_000L)){
            long begin=System.nanoTime();
            long deadline=begin+Math.min(600_000L,workLimit(3_000_000L)-frameWorkNanos);
            drainMainQueue(deadline);
            if(System.nanoTime()-begin+frameWorkNanos<workLimit(3_500_000L))requestData(System.currentTimeMillis());
            frameWorkNanos+=System.nanoTime()-begin;
        }
        // Refill under the same frame budget at ground level too. Restricting
        // this to 20Hz ticks restricted mesh input throughput during loading.
        if(frameWorkNanos<workLimit(3_500_000L)){
            long begin=System.nanoTime();requestMeshes(System.currentTimeMillis());
            frameWorkNanos+=System.nanoTime()-begin;
        }
        if(cacheDir!=null&&(currentCacheSave!=null||!cacheSaves.isEmpty())){
            long begin=System.nanoTime();
            processCacheSaves(begin+Math.max(0,Math.min(250_000L,workLimit(4_500_000L)-frameWorkNanos)),false);
            long elapsed=System.nanoTime()-begin;frameWorkNanos+=elapsed;
            maxCacheSnapshotMicros=Math.max(maxCacheSnapshotMicros,elapsed/1000d);
        }
        processMeshResults();
        if(frameWorkNanos<workLimit(4_000_000L)){
            long begin=System.nanoTime();
            gpu.maintain(begin+Math.min(200_000L,workLimit(4_000_000L)-frameWorkNanos));
            frameWorkNanos+=System.nanoTime()-begin;
        }
    }

    private void renderImpl(FloatBuffer modelView, FloatBuffer gameProj, double eyeX, double eyeY, double eyeZ, float nativeYOffset) {
        if (frameDrawn)
            return;
        frameDrawn = true;
        lastEyeX=eyeX;lastEyeY=eyeY;lastEyeZ=eyeZ;
        double zoom = LodZoom.magnification();
        view.update(modelView,gameProj,Minecraft.getMinecraft().displayWidth,Minecraft.getMinecraft().displayHeight,zoom);
        // At high magnification several overlapping frames can cross the lens
        // between client ticks. Classify turns at the renderer's cadence.
        if (zoom > 1.05 && !loadingCoverage && radialSeedCoverage() && zoomViewTiers.update(view, zoomDetailLimit)) {
            zoomDetailLimit = zoomViewTiers.resumedTier();
            recoveringZoomDirection = zoomDetailLimit == LodZoomViewTiers.FIRST_TIER;
            if (recoveringZoomDirection) ++zoomViewRestarts;
            else ++zoomViewRestores;
            selectionBuild = null;
            selectionDirty = true;
        }
        if (!gpuReady) {
            if (gpuFailed)
                return;
            gpuReady = gpu.init();
            gpuFailed = !gpuReady;
            if (!gpuReady)
                return;
        }
        LodColors.ensureBuilt();
        serviceLoadingWork();

        float maxEnd = Config.lodDistance * 16f;

        // Every terrain point is below the world envelope. At satellite height
        // a tiny fixed near plane wastes almost all depth precision, especially
        // through a zoom lens. This bound remains below the closest possible
        // visible terrain even at the game's widest supported field of view.
        float near = Math.max(8f,(float)(altitudeGap()*.1));
        float far = (float)Math.hypot(maxEnd,altitudeGap()) * 1.3f + 256f;
        // The real terrain's far clipping plane: past it, real chunks are clipped away, so the LOD must
        // show there even where the mask says a real chunk exists.
        float m10 = gameProj.get(10), m14 = gameProj.get(14);
        realNear=m14/(m10-1f);
        realFar = LodClipRange.farLowerBound(m10,m14);
        FloatBuffer proj = gpu.lodProjection(gameProj, near, far);

        if(frustumCache.update(modelView,proj,eyeX,eyeY,eyeZ,nativeYOffset)){
            mvMat.load(modelView);
            modelView.position(0);
            projMat.load(proj);
            proj.position(0);
            Matrix4f.mul(projMat, mvMat, mvpMat);
            frustum.extractPlanes(mvpMat);
        }

        boolean canCullHorizon=canCullHorizon(eyeX,eyeY,eyeZ,(LodHooks.RenderView)Minecraft.getMinecraft().renderGlobal);
        if(canCullHorizon)++horizonDrawReadyFrames;else if(horizon.matches(eyeX,eyeY,eyeZ))++horizonDrawBlockedFrames;
        updateVisibility(canCullHorizon);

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
                anchorX >> 4, anchorZ >> 4, camCx, camCz, realFar, flatProfile!=null, nativeYOffset-0.001f,visibilityRevision);
    }

    // ------------------------------------------------------------------------------------------------

    void updateVisibility(boolean canCullHorizon) {
        if(!visibilityState.reuse(drawTilesRevision,drawGeometryRevision,frustumCache.revision(),horizon,horizon.revision(),canCullHorizon)){
            List<LodTile> reused=previousVisible;previousVisible=visible;visible=reused;visible.clear();
            boolean sameVisibility=true;
            statDrawnVertices=0;statHorizonCulled=0;statFurthestVisible=0;
            long horizonQueryBudget=Math.max(0,Math.min(250_000L,workLimit(4_500_000L)-frameWorkNanos)),horizonQuerySpent=0;
            long deferredBefore=horizonQueriesDeferred;
            for (LodTile t : drawTiles) {
                if (t.covered || t.gpuVertexCount <= 0)continue;
                if (!frustumCache.visible(t))continue;
                if(canCullHorizon){
                    boolean hidden=false;
                    if(t.horizonQueryValid(horizon)){++horizonQueryCacheHits;hidden=t.hiddenByHorizon(horizon);}
                    else if(horizonQuerySpent<horizonQueryBudget){
                        long queryStart=System.nanoTime();hidden=t.hiddenByHorizon(horizon);
                        horizonQuerySpent+=System.nanoTime()-queryStart;++horizonQueriesBuilt;
                    }else ++horizonQueriesDeferred;
                    if(hidden){++statHorizonCulled;continue;}
                }
                if(sameVisibility&&(visible.size()>=previousVisible.size()||previousVisible.get(visible.size())!=t))sameVisibility=false;
                t.wasDrawn=true;
                visible.add(t);statFurthestVisible=Math.max(statFurthestVisible,tileDistance(t));statDrawnVertices+=t.gpuVertexCount;
            }
            statDrawnTiles=visible.size();
            if(!sameVisibility||visible.size()!=previousVisible.size()||visibleMaskRevision!=drawMaskRevision)++visibilityRevision;
            visibleMaskRevision=drawMaskRevision;
            frameWorkNanos+=horizonQuerySpent;
            visibilityState.record(drawTilesRevision,drawGeometryRevision,frustumCache.revision(),horizon,horizon.revision(),canCullHorizon,horizonQueriesDeferred==deferredBefore);
        }
    }

    private void shutdown() {
        selectionBuild=null;
        LodGenerator.reset(null, EPOCHS.incrementAndGet());
        // Apply what already arrived, then save everything.
        Runnable r;
        while ((r = mainQueue.poll()) != null) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
        for (LodStore.Region reg : store.regions.valueCollection())
            saveRegion(reg);
        if(cacheDir!=null&&flatProfile==null){
            // No later tick applies data to this store. Its frozen tile arrays
            // can be copied by the writer during the explicit loading transition.
            processCacheSaves(Long.MAX_VALUE,true);
            // Edits to an already queued region remained dirty. Append a final
            // snapshot after its older job, so exit preserves those edits too.
            for(LodStore.Region reg:store.regions.valueCollection())saveRegion(reg);
            processCacheSaves(Long.MAX_VALUE,true);
            try{CACHE_WRITER.submit(()->{}).get(10,TimeUnit.SECONDS);}
            catch(InterruptedException error){Thread.currentThread().interrupt();}
            catch(ExecutionException|TimeoutException error){System.out.println("[Neodymium LOD] Cache flush still pending: "+error);}
        }
        meshExec.shutdownNow();
        ioExec.shutdown();
        try {
            ioExec.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        meshResults.clear();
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
                + (gen > 0 ? LodGenerator.generationNanos.get() / gen / 1000 : 0) + "us avg), mesh " + m.meshInFlight.get()
                + (Config.lodLoadingFog?", loading fog " + (int)m.loadingFog.end():"") + ", mask " + m.maskCount());
        return out;
    }
}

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
import makamys.neodymium.renderer.WorldCurvature;
import makamys.neodymium.renderer.TeleportTransition;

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
    private int overviewLevel;
    private int zoomDetailLimit=LodZoomViewTiers.FIRST_TIER,selectedZoomDetailLimit=LodZoomViewTiers.FIRST_TIER;
    private static final boolean HALF_TERRAIN_ZOOM=Boolean.getBoolean("neodymium.lod.benchmarkHalfTerrainZoom");
    private final LodZoomViewTiers zoomViewTiers = new LodZoomViewTiers();
    private long zoomViewRestarts, zoomViewRestores;
    private boolean recoveringZoomDirection;
    private double lastRequestedZoom = 1;
    private boolean selectedZoomDetailCapped,selectedZoomed;
    private static final int MAX_PENDING_ZOOM_GROUPS = 16;
    private static final int MAX_LOCAL_ZOOM_BRANCHES = 4;
    private static final boolean LOCAL_ZOOM_BRANCHES = Boolean.getBoolean("neodymium.lod.localZoomBranches");
    private static final boolean VIEWPORT_ZOOM_ADVANCE = Boolean.getBoolean("neodymium.lod.viewportZoomAdvance");
    private volatile boolean directZoomSamples;
    private long zoomStillSince, zoomStillRevision;
    private double zoomStillX,zoomStillY,zoomStillZ;

    boolean directZoomSamples(){return directZoomSamples;}

    /** Bounded counters for visual captures; does not enumerate the world. */
    public static Map<String,Object> aimStatistics(){
        Map<String,Object> s=new LinkedHashMap<>();
        LodManager m=instance;
        if(m==null)return s;
        LodHorizonFocus.Plan p=m.aimPlan;
        int drawn=0,ready=0;
        if(p!=null)for(LodTile t:p.work){
            if(m.drawTileKeys.contains(t.key))++drawn;
            if(coverageMeshReady(t))++ready;
        }
        s.put("aimLens",LodZoom.selected());
        s.put("aimPlans",m.aimPlans);
        s.put("aimFirstArrivals",m.mainQueue.delivered());
        s.put("aimSlots",p==null?0:p.sourceSlots);
        s.put("aimTiles",p==null?0:p.work.size());
        s.put("aimReady",ready);s.put("aimInDrawList",drawn);
        s.put("aimIssued",m.aimRequests);s.put("aimBeforePress",m.aimIdleRequests);
        s.put("aimProbeSize",p==null||p.fan==null?0:p.fan.count());
        s.put("aimProbeIssued",m.probeReads);
        s.put("aimProbeSupports",m.aimWaves.measuredSupports());
        s.put("aimEarlyBridgeArrivals",m.mainQueue.bridgeCount());
        s.put("aimEarlyCredits",m.turnedOver);
        s.put("aimRimChecks",m.store.rimChecks);
        s.put("aimEqualRims",m.store.sameRims);
        s.put("aimRimMicros",m.store.rimNanos/1000d);
        s.put("aimPackingDispatches",LodGpuNoise.packingDispatches);
        s.put("aimPackingColumns",LodGpuNoise.packingColumns);
        s.put("aimRestoredBranches",m.returnBranches==null?0:m.returnBranches.size());
        s.put("aimQuadrantSamples",m.aimQuadrantSamples);
        s.put("aimWorkerReductions",m.aimWorkerReductions);
        s.put("aimPreparedContacts",m.preparedContacts);
        s.put("aimWorkerReductionFailures",m.aimWorkerReductionFailed?1:0);
        s.put("aimRetiredUndrawnTiles",m.aimAbandonedTiles);
        s.put("aimPlannerMaxMicros",m.aimMaxMicros);
        s.put("aimBoostedFrames",m.aimBudget.boostedFrames);
        s.put("aimPressureBrakes",m.aimBudget.brakes);
        s.put("aimQueueDeferrals",m.aimQueueDeferrals);
            s.put("aimSpareDispatches",m.aimSpareDispatches);
        s.put("aimAcceleratedSelections",m.aimRebuilds);
        s.put("aimContactCount",p==null?0:p.contacts.size());
        s.put("aimContactSubmissions",m.contactSubmissions);
        s.put("maxContactBurstMicros",m.maxContactBurstMicros);
        s.put("aimInstantPress",m.aimWaves.pressingCold());
        s.put("surfacePatches",m.surfacePatches);s.put("surfaceOwners",m.surfaceOwners);
        s.put("heldSurfaceAddresses",m.panSurfaces.size());
        s.put("maxSurfaceMicros",m.maxSurfaceMicros);
        s.put("surfacePublishes",m.surfacePublishes);
        s.put("aimTier",m.zoomDetailLimit);
        s.put("zoomPending",m.zoomRefinementPending());
        s.put("coverage",m.coverage);
        return s;
    }

    private final LodHorizonFocus aimPredictor=new LodHorizonFocus();
    private final LodAimWaves aimWaves=new LodAimWaves();
    private volatile LodHorizonFocus.Plan aimPlan;
    private final LodHorizonFocus.Returns recentAims=new LodHorizonFocus.Returns();
    private final LodPanSurfaces panSurfaces=new LodPanSurfaces();
    private final LodContactStream contactStream=new LodContactStream();
    private long contactSubmissions;
    private double maxContactBurstMicros;
    private LodHorizonFocus.Aim heldAim;
    private LodLongSet returnBranches;
    private final LodAimBudget aimBudget=new LodAimBudget();
    private volatile boolean extraAimWork;
    private long aimWorkUntil,aimQueueDeferrals;
    private long aimSpareDispatches;

    boolean acceleratedAim(){return extraAimWork;}
    boolean hasActiveAim(){return aimPlan!=null&&!loadingCoverage&&!awaitingJumpSelection&&Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY;}
    static boolean acceleratedGpuAim(){return instance!=null&&instance.extraAimWork;}
    static boolean activeGpuAim(){return instance!=null&&instance.hasActiveAim();}
    static boolean burstGpuAim(){
        LodManager m=instance;
        if(m==null||!m.hasActiveAim())return false;
        long now=System.nanoTime();
        return m.extraAimWork||m.aimWaves.feedingBelt(now)||m.aimWaves.pressingCold()&&now<m.aimWorkUntil-4_500_000_000L;
    }
    static boolean isLoadingCoverage(){return instance!=null&&instance.loadingCoverage;}
    static boolean boostingZoom(){
        LodManager m=instance;
        return m!=null&&!m.loadingCoverage&&m.selectedZoomed&&m.zoomRefinementPending()
                &&Config.lodLoadingSpeed>=LodLoading.ZOOM_BURST;
    }
    static boolean refiningOverview(){return instance!=null&&instance.overviewLevel>0&&!instance.selectedZoomed;}
    public static int overviewStage(){return instance==null?0:instance.overviewLevel;}
    static boolean packSurvey(){
        LodManager m=instance;
        return m!=null&&m.aimPlan!=null&&m.aimPlan.fan!=null
                &&m.aimBudget.packSurvey(m.mainQueue.size(),LodGenerator.gpuOutstanding());
    }

    private void updateAimBudget(long now){
        boolean active=aimPlan!=null && now<aimWorkUntil && !loadingCoverage && !awaitingJumpSelection
                && !LodLoading.turbo() && Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY;
        // A queue full of *finished* samples needs more publication time,
        // not a 50 ms cooldown. Bound new input separately in requestData.
        extraAimWork=aimBudget.frame(now,active,active&&retainedCachePressure());
    }
    private long aimPlans,aimAbandonedTiles,aimRequests,aimIdleRequests,aimRebuilds;
    private int aimSourceCursor;
    private int probeCursor;
    private long probeReads;
    private long aimQuadrantSamples;
    private long aimWorkerReductions;
    private long preparedContacts;
    private volatile boolean aimWorkerReductionFailed;
    private double aimMaxMicros;
    private boolean aimPromotion;

    private boolean aimed(long key){
        LodHorizonFocus.Plan p=aimPlan;
        return p!=null&&p.keys.contains(key);
    }

    boolean aimedSource(int cx,int cz){
        LodHorizonFocus.Plan p=aimPlan;
        return p!=null&&p.finer(cx,cz,-1)>=0;
    }

    private void dropAim(){
        if(aimPlan==null)return;
        for(LodTile t:aimPlan.work)if(!drawTileKeys.contains(t.key))++aimAbandonedTiles;
        aimBudget.cancel();extraAimWork=false;aimWorkUntil=0;
        store.forgetRims();
        aimPlan=null;selectionDirty=true;meshScanCursor=0;wakeMeshRequests();
        contactStream.reset(null);
        probeCursor=0;
        returnBranches=null;
    }

    private void resetAim(){
        panSurfaces.clear();
        resetPrediction();
    }

    private void resetPrediction(){
        aimPredictor.update(null,0);
        aimWaves.reset(null,0);
        heldAim=null;returnBranches=null;recentAims.clear();
        dropAim();
    }

    private void prepareAim(double x,double y,double z,boolean wheel){
        if(Config.lodLoadingSpeed!=LodLoading.ZOOM_PRIORITY || loadingCoverage || awaitingJumpSelection
                || !radialSeedCoverage() || y>320
                || LodLoading.turbo()){
            resetAim();return;
        }
        long start=System.nanoTime();
        LodHorizonFocus.Aim next=view.aim(x,y,z,LodZoom.selected());
        boolean waves=LodSurfaceSurvey.waves();
        boolean continuous=panSurfaces.observe(waves&&LodZoom.requested()>1&&!retainedCachePressure()?next:null);
        if(wheel&&continuous)panSurfaces.capture(aimPlan,drawTileKeys,visible);
        // Below 16x stop prediction, but keep revalidating the visible meshes
        // from the last wheel stop against the ordinary draw selection.
        if(LodZoom.selected()<16){
            resetPrediction();
            return;
        }
        boolean full=next!=null&&LodZoom.requested()==next.zoom()&&LodZoom.magnification()==next.zoom();
        if(heldAim!=null&&(!full||!heldAim.matches(next))){
            // This list is still the previous frame's actual visible set.
            if(!retainedCachePressure())recentAims.remember(heldAim,visible,start);
            heldAim=null;
        }
        boolean survey=LodSurfaceSurvey.active();
        if(aimPredictor.update(next,start)){
            if(!wheel&&continuous&&full)panSurfaces.capture(aimPlan,drawTileKeys,visible);
            dropAim();
            if(survey)LodSurfaceSurvey.reset();
            if(waves)aimWaves.reset(next,start);
        }
        if(full&&aimPlan!=null)heldAim=next;
        if(!survey&&!waves&&returnBranches==null)aimPredictor.review(start,aimPlan);
        if(survey&&aimPlan!=null)return;
        if(waves&&!aimWaves.due(start))return;
        if(!aimPredictor.due(start,LodZoom.requested()>1) || retainedCachePressure())return;
        if(waves)aimWaves.begin(!full&&LodZoom.requested()>1,
                LodZoom.requested()==1&&LodZoom.magnification()==1,
                canGenerate&&Config.lodGenerate&&DIRECT_INDEXED_SEEDS&&savedRegions!=null&&flatProfile==null);
        // The wave scan also revisits newly available terrain during dwell.
        // Only lend the additional 0.4 ms while the frame can absorb it.
        long slice=(waves||aimPlan==null&&LodZoom.requested()>1)&&frameWorkNanos<workLimit(1_000_000L)
                ?800_000L:400_000L;
        LodHorizonFocus.Plan plan=survey?LodSurfaceSurvey.step(store,System.currentTimeMillis(),start+slice)
                :waves?aimWaves.step(store,drawTileKeys,LodSettings.radius(),System.currentTimeMillis(),start+slice)
                :aimPredictor.step(store,drawTileKeys,LodSettings.radius(),System.currentTimeMillis(),start+slice);
        if(plan!=null)returnBranches=recentAims.lookup(next,start);
        if(plan!=null&&(!plan.work.isEmpty()||returnBranches!=null)){
            long touchTime=System.currentTimeMillis();
            for(LodTile t:plan.work)touch(t,touchTime);
            aimPlan=plan;++aimPlans;meshScanCursor=0;wakeMeshRequests();
            contactStream.reset(plan,waves&&aimWaves.feedingBelt(start)?next:null);
            bridgeCursor=0;
            aimSourceCursor=0;
            if(LodAimTrace.active!=null)LodAimTrace.active.plan(plan);
            aimWorkUntil=start+6_000_000_000L;
            selectionDirty=true;aimPromotion=true;
            surfaceDirty=true;
        }
        long elapsed=System.nanoTime()-start;
        frameWorkNanos+=elapsed;
        aimMaxMicros=Math.max(aimMaxMicros,elapsed/1000d);
        if(LodWorkTrace.ENABLED)LodWorkTrace.end(LodWorkTrace.Op.AIM,start);
    }

    private long nextFirstRead;
    private int bridgeCursor;
    private long bridgeSamples;

    // A coherent raw packet can reach the server queue ceiling while
    // there are idle validated density workers. The next visible bank
    // then waits for both the queue and a general tree walk. Start
    // independently from the full-width support survey instead. Probe
    // only already indexed, unvisited misses, never enqueue a fallback.
    private long turnedOver;
    private void feedBridges(int retired){
        LodHorizonFocus.Plan p=aimPlan;
        if(p==null||p.work.isEmpty()||savedRegions==null||!DIRECT_INDEXED_SEEDS
                ||!canGenerate||!Config.lodGenerate||!radialSeedCoverage()
                ||flatProfile!=null||LodGenerator.checkedSparsePending()!=0)return;
        int queued=mainQueue.size(),pending=LodGenerator.sparseOutstanding.get();
        int slots=aimBudget.bridgeSlots(queued,pending,LodGenerator.sparseLimit(this));
        boolean credited=slots==0&&retired>0&&aimWaves.pressingCold();
        if(credited)slots=aimBudget.turnedOver(retired,queued+pending+ioOutstanding.get()
                +LodGenerator.queued.get(),pending,512+MAX_IO_OUTSTANDING);
        long remaining=workLimit(3_400_000L)-frameWorkNanos;
        if(slots==0||remaining<120_000L)return;
        long start=System.nanoTime(),deadline=start+Math.min(230_000L,remaining);
        int[] budget={slots,2,96};
        int end=Math.min(p.work.size(),bridgeCursor+192);
        long now=System.currentTimeMillis();
        while(bridgeCursor<end&&budget[0]>0&&budget[2]>0&&System.nanoTime()<deadline){
            LodTile t=p.work.get(bridgeCursor++);
            if(t.level!=3||t.isCompleteFor()||t.covered)continue;
            if(credited&&!p.bridgeSource(t.tx<<3,t.tz<<3,System.nanoTime()))continue;
            int before=budget[0];
            requestTileData(t,4,now,budget,true,false,true,0);
            // Prefer completing this footprint over spreading jobs,
            // but a blocked lookup must not stall other eligible rows.
            if(before!=budget[0]&&budget[0]==0)--bridgeCursor;
        }
        if(bridgeCursor>=p.work.size())bridgeCursor=0;
        bridgeSamples+=slots-budget[0];
        if(credited)turnedOver+=slots-budget[0];
        aimRequests+=slots-budget[0];
        frameWorkNanos+=System.nanoTime()-start;
    }

    // Empty cache-region replies contain no terrain. They can unblock a
    // row of real raw requests before the next bulk refill. This is still
    // the normal read -> native/saved -> server/validated worker path.
    private void feedFirstReads(){
        LodHorizonFocus.Plan p=aimPlan;
        long start=System.nanoTime();
        if(p==null||p.contacts.isEmpty()||start<nextFirstRead||flatProfile!=null)return;
        long remaining=workLimit(3_400_000L)-frameWorkNanos;
        if(remaining<80_000L)return;
        nextFirstRead=start+5_000_000L;
        int inflight=ioOutstanding.get(),queued=LodGenerator.queued.get();
        int room=Math.min(MAX_IO_OUTSTANDING-inflight,generationQueueLimit()-queued);
        // The normal FIFO can hold 512 callbacks plus one packet already
        // in flight. Never grow this envelope, or claim the last quarter
        // of the outstanding I/O budget from non-contact work.
        int space=Math.min(512+MAX_IO_OUTSTANDING-mainQueue.size()-inflight-queued,
                room-MAX_IO_OUTSTANDING/4);
        if(space<=0)return;
        int packet=Math.min(32,space);
        int[] budget={packet,4};
        long deadline=start+Math.min(remaining,310_000L),now=System.currentTimeMillis();
        if(aimSourceCursor>=p.firstReads.size())aimSourceCursor=0;
        int end=Math.min(aimSourceCursor+96,p.firstReads.size());
        while(aimSourceCursor<end&&budget[0]>0&&System.nanoTime()<deadline)
            requestTileData(p.firstReads.get(aimSourceCursor++),4,now,budget,false,false,true,0);
        aimRequests+=packet-budget[0];
        frameWorkNanos+=System.nanoTime()-start;
    }

    // A transect cannot issue a regular read or a server fallback.
    // Share, don't grow, this refill's admission limit. A cold index,
    // visits, edits, worker pressure and incomplete validation fail open
    // to the normal independent survey. Keep the contact lane first.
    private void sampleFan(LodHorizonFocus.Plan p,int[] budget,int reserve,boolean indexedOnly){
        LodReliefFan fan=p.fan;
        if(fan==null||probeCursor>=fan.length()
                ||!canGenerate||!Config.lodGenerate||savedRegions==null||flatProfile!=null
                ||LodGenerator.checkedSparsePending()!=0)return;
        int free=LodGenerator.sparseLimit(this)-LodGenerator.sparseOutstanding.get();
        int slots=aimBudget.surveySlots(mainQueue.size(),free,budget[0]-reserve);
        if(slots<4)return;
        int attempts=indexedOnly?Math.min(64,budget[2]/3):64;
        int[] packet={slots,0,attempts};
        long deadline=System.nanoTime()+200_000L;
        int end=Math.min(fan.length(),probeCursor+96);
        while(probeCursor<end&&packet[0]>0&&packet[2]>0&&System.nanoTime()<deadline){
            long key=fan.address(probeCursor++);
            if(key==0||requested.containsKey(key))continue;
            int cx=chunkKeyX(key),cz=chunkKeyZ(key);
            if(generationLevel(cx,cz)!=3||!savedRegions.indexedUnvisitedMiss(cx,cz))continue;
            if(store.regionFor(3,cx>>3,cz>>3).state!=LodStore.REGION_LOADED)continue;
            if(LodReliefFan.highest(store.get(3,cx>>3,cz>>3),cx,cz)>=0)continue;
            request(cx,cz,0,packet,true);
        }
        probeReads+=slots-packet[0];
        if(indexedOnly)budget[2]-=attempts-packet[2];
        budget[0]-=slots-packet[0];
    }

    private void requestAim(long now,int[] budget,boolean immediateOnly){
        LodHorizonFocus.Plan p=aimPlan;
        if(p==null || budget[0]<4)return;
        int before=budget[0],reserve=extraAimWork?(before+15)/16:(before+7)/8;
        boolean outstanding=false;
        // The support zipper is not a source schedule. At L4 it takes
        // 256 reads to finish one support, versus one for a raw contact.
        // Rays lead, except when the whole four-source packet must
        // arrive together to avoid reopening its adjacent edges.
        // Keep the regular fallback scan, queue caps and non-aim reserve.
        if(!immediateOnly&&!p.contacts.isEmpty()){
            boolean first=aimWaves.feedingBelt(System.nanoTime());
            int floor=before-(first?2:1)*(before-reserve)/3;
            List<LodTile> inputs=first?p.firstReads:p.contacts;
            if(first&&aimSourceCursor>=inputs.size())aimSourceCursor=0;
            int end=Math.min(inputs.size(),aimSourceCursor+192);
            while(aimSourceCursor<end&&budget[0]>floor){
                LodTile t=inputs.get(aimSourceCursor++);
                requestTileData(t,4,now,budget,false,false,true,floor);
            }
        }
        sampleFan(p,budget,reserve,immediateOnly);
        for(LodTile t:p.work){
            if(budget[0]<=reserve||immediateOnly&&budget[2]<=0){outstanding=true;break;}
            if(t.covered||t.isCompleteFor())continue;
            // A raw foreground request cannot use a sparse-only worker
            // slot. Save those probes for eligible bridges. Ordinary
            // admission above/below this lane still services all levels.
            if(immediateOnly&&!sparseAtLevel(t.level))continue;
            outstanding=true;
            requestTileData(t,4,now,budget,immediateOnly,false,true,reserve);
        }
        if(!outstanding)aimWorkUntil=0;
        aimRequests+=before-budget[0];
        if(LodZoom.requested()<=1)aimIdleRequests+=before-budget[0];
    }

    void updateZoomDispatch(long now,long revision,double x,double y,double z,boolean eligible){
        if(!eligible||zoomStillSince==0||revision!=zoomStillRevision||x!=zoomStillX||y!=zoomStillY||z!=zoomStillZ){
            zoomStillSince=eligible?now:0;
            zoomStillRevision=revision;
            zoomStillX=x;zoomStillY=y;zoomStillZ=z;
            directZoomSamples=false;
        }else if(now-zoomStillSince>=500_000_000L&&!directZoomSamples){
            directZoomSamples=true;
        }
    }

    private int earlyZoomAdvances, lastEarlyZoomFrom, lastEarlyZoomPending, lastEarlyZoomTotal;
    private long zoomReadinessSkippedDemands;
    private double lastEarlyZoomSeconds = -1;
    private static final boolean VISIBLE_REFINEMENT_ORDER=Boolean.getBoolean("neodymium.lod.benchmarkVisibleRefinementOrder");
    private List<LodTile> zoomPromotionWork = List.of();
    private List<LodTile> zoomBranchWork = List.of(), publishedZoomBranchNodes = List.of();
    private int publishedFinalZoomBranches;
    private double firstLocalFinalGroupSeconds = -1;
    private List<Integer> firstLocalFinalTile = List.of();
    private LodLongSet zoomPromotionParents = new LodLongSet();
    private boolean promoteFinalZoomGroups;
    private int visibleZoomGroups, pendingZoomGroups;
    private long zoomPromotionRequests;
    private double firstFinalZoomGroupSeconds = -1;
    private double initialDrawSeconds = -1;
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
        return loadingCoverage||selectedLoadingCoverage!=loadingCoverage||overviewLevel>0&&!selectedZoomed||refinementFrontierPending||zoomRefinementPending()
                ||lastSelectMs==0||selectedGlobeHorizon!=globeHorizon||selectedGlobeDetailTier!=globeDetailTier
                ||selectedViewRevision!=view.revision()&&!globeSelectionStillMatches()
                ||camX!=lastSelectX||camY!=lastSelectY||camZ!=lastSelectZ
                ||nativeOwnershipRevision!=selectedOwnershipRevision||horizonPolicyRevision!=selectedHorizonPolicyRevision
                ||nativeCoverageRevision!=selectedNativeCoverageRevision||drawPromotionRevision!=selectedDrawPromotionRevision;
    }
    /** Full resident census for the opt-in recorder, after the settled timing sample only. */
    public static Map<String,Object> benchmarkDetachedCensus() {
        Map<String,Object> result = new LinkedHashMap<>();
        LodManager m=instance;
        if(m==null)return result;
        long begin=System.nanoTime(), payload=0, emptyPayload=0;
        long[][] levels=new long[LodMath.MAX_LEVEL+1][3];
        for(LodTile t:m.store.tiles.valueCollection()){
            long[] counts=levels[t.level];
            counts[0]++;
            if(!t.hasDetachedStorage())continue;
            counts[1]++;
            long bytes=8L*LodMath.CELL_COUNT;
            payload+=bytes;
            boolean empty=true;
            for(int i=0;i<LodMath.CELL_COUNT;i++)if(t.detachedAt(i)!=0){empty=false;break;}
            if(empty)emptyPayload+=bytes;else counts[2]++;
        }
        result.put("fields",java.util.Arrays.asList("tiles","allocated","currentlyNonzero"));
        result.put("byLevel",levels);
        result.put("allocatedPayloadBytes",payload);
        result.put("currentlyZeroPayloadBytes",emptyPayload);
        result.put("censusMillis",(System.nanoTime()-begin)/1e6);
        return result;
    }
    public static Map<String,Object> statistics() {
        Map<String,Object> s=new LinkedHashMap<>();LodManager m=instance;
        s.put("enabled",m!=null&&Config.lodEnabled);s.put("radiusBlocks",Config.lodDistance*16);
        s.put("readinessVersion","published-demand-v2");
        if(m!=null){s.put("loadingPreviewCandidates",m.loadingMeshTiles.size());s.put("loadingPreviewMeshRequests",m.loadingPreviewWork.size());}
        if(m!=null){s.put("refinementFrontierPending",m.refinementFrontierPending);s.put("gpuDeferredUploads",m.gpu.deferredUploads);}
        if(m!=null){s.put("globeDetailTier",m.globeDetailTier);s.put("globeDetailReady",m.selectedGlobeReady&&m.selectedGlobeDetailTier==m.globeDetailTier);}
        if(m!=null){s.put("firstFineGlobeSeconds",m.firstFineGlobeSeconds);}
        if(m!=null){s.put("gpuReclaimedMeshes",m.gpu.reclaimedMeshes);s.put("gpuReclaimedMeshBytes",m.gpu.reclaimedMeshBytes);}
        if(m!=null){s.put("gpuVertexBytes",m.gpu.vertexBytes());s.put("deferredQuadMaterials",m.gpu.deferredQuadMaterials());}
        s.put("allocationPolicyVersion","paged-packed-retirement-v3");
        s.put("nativeMaskStorageVersion","reused-columns-v1");
        s.put("nativeSchedulingPolicy","shared-frame-quota-v2");
        s.put("loadingPriorityPolicy",LodLoadingPriority.POLICY);
        s.put("focusPriorityPolicy",LodView.FOCUS_VERSION);
        s.put("visibleRefinementPriority",VISIBLE_REFINEMENT_ORDER);
        s.put("fallbackCoveragePolicy","bounded-retained-4x4-mesh-and-requested-detail-v7");
        s.put("nativeWaterFloorPolicy","physical-bed-translucency-v3");
        if(m!=null)s.put("partialParentDraws",m.gpu.partialParentDraws);
        if(m!=null)s.put("cutRimQuads",m.gpu.cutRimQuads);
        s.put("detailMetric","radial-range");
        if(m!=null){s.put("surfaceNearFirst",m.surfaceNearFirst());s.put("nearPriorityRadius",m.surfaceNearFirst()?2048:384);}
        if(m!=null){s.put("gpuPages",m.gpu.pageCount());s.put("gpuPageHeadroomDeferrals",m.gpu.pageHeadroomDeferrals);s.put("gpuPageMoves",m.gpu.pageMoves);s.put("gpuPageMoveBytes",m.gpu.pageMoveBytes);s.put("gpuPageMoveFailures",m.gpu.pageMoveFailures);s.put("gpuPagesReleased",m.gpu.pagesReleased);}
        if(m!=null){s.put("originGroupBuilds",m.gpu.originGroupBuilds);s.put("originGroupReuses",m.gpu.originGroupReuses);s.put("originMapLookups",m.gpu.originMapLookups);}
        if(m!=null){s.put("rawIndirectCommands",m.gpu.rawCommandCount());s.put("submittedIndirectCommands",m.gpu.submittedIndirectCount());
            s.put("batchedIndexUploadBytes",m.gpu.batchIndexBytes());s.put("initialDrawSeconds",m.initialDrawSeconds);}
        s.put("screenCompositeEnabled",LodGpu.SCREEN_COMPOSITE);
        if(m!=null){s.put("screenCompositeHits",m.gpu.screenCompositeHits);s.put("screenCompositeMisses",m.gpu.screenCompositeMisses);
            s.put("screenCompositeReprojections",m.gpu.screenCompositeReprojections);
            s.put("screenCompositeGlobeCaptures",m.gpu.screenCompositeGlobeCaptures);
            s.put("screenCompositeCaptures",m.gpu.screenCompositeCaptures);s.put("screenCompositeBytes",m.gpu.compositeBytes());}
        if(m!=null){s.put("commandGroupBuilds",m.gpu.commandGroupBuilds);s.put("commandGroupReuses",m.gpu.commandGroupReuses);s.put("commandCacheBytes",m.gpu.commandCacheBytes());}
        if(m!=null){s.put("nativeClipNear",m.realNear);s.put("nativeClipFarLowerBound",m.realFar);}
        if(m!=null){s.put("completedMeshResultsPending",m.meshResults.size());s.put("meshPayloadReuses",m.meshPayloads.reuses());}
        if(m!=null){s.put("selectionNativeChangesRetained",m.selectionNativeChangesRetained);s.put("selectionPolicyCancellations",m.selectionPolicyCancellations);s.put("selectionProofWaitFrames",m.selectionProofWaitFrames);}
        if(m!=null){s.put("meshRequestMaxMicros",m.maxMeshRequestMicros);s.put("meshScanCursor",m.meshScanCursor);}
        if(m!=null){s.put("unpublishedDemand",m.hasUnpublishedDemand());s.put("backgroundSelectionPending",m.selectionBuild!=null&&!m.hasUnpublishedDemand());}
        if(m!=null){s.put("frameWorkBudgetMicros",LodLoading.frameBudget(FRAME_WORK_BUDGET_NANOS)/1000);s.put("rendererSpeedup",LodLoading.turbo());s.put("loadingSpeed",Config.lodLoadingSpeed);s.put("selectionSliced",SLICED_SELECTION);s.put("selectionBuildPending",m.selectionBuild!=null);s.put("selectionSlices",m.selectionSlices);s.put("selectionBuildPhase",m.selectionBuild==null?-1:m.selectionBuild.phase);}
        if(LodWorkTrace.ENABLED)s.put("workDiagnostics",LodWorkTrace.snapshot());
        if(m!=null){s.put("horizonQueriesBuilt",m.horizonQueriesBuilt);s.put("horizonQueryCacheHits",m.horizonQueryCacheHits);s.put("horizonQueriesDeferred",m.horizonQueriesDeferred);}
        if(m!=null&&m.frustumCache!=null){s.put("frustumCacheVersion","draw-matrices-mesh-regions-v2");s.put("frustumTests",m.frustumCache.tests);s.put("frustumCacheHits",m.frustumCache.hits);
            s.put("frustumRegions",LodFrustumCache.REGIONS);s.put("frustumRegionTests",m.frustumCache.regionTests);s.put("frustumRegionAccepts",m.frustumCache.regionAccepts);s.put("frustumRegionRejects",m.frustumCache.regionRejects);}
        if(m!=null&&m.visibilityState!=null){s.put("visibilityCacheVersion","draw-bounds-view-horizon-v2");s.put("visibilityBuilds",m.visibilityState.builds);s.put("visibilityReuses",m.visibilityState.reuses);s.put("drawListReuses",m.drawListReuses);}
        if(m!=null){s.put("horizonDrawProofVersion",PARTIAL_HORIZON_PROOFS?"native-ray-prism-per-source-v4":"native-ray-prism-v3");s.put("horizonDrawReadyFrames",m.horizonDrawReadyFrames);s.put("horizonDrawBlockedFrames",m.horizonDrawBlockedFrames);s.put("horizonActiveNativeColumns",m.horizonColumns.size());s.put("horizonProofsRetired",m.horizonProofsRetired);
             s.put("horizonDrawPartialFrames",m.horizonDrawPartialFrames);s.put("horizonDrawProvenTilesTotal",m.horizonDrawProvenTilesTotal);
             s.put("motionHorizonProofs",MOTION_HORIZON_PROOFS);s.put("horizonDrawExpandedFrames",m.horizonDrawExpandedFrames);}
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
        if(m!=null&&LodSettings.fullWorld()){
            long area=0;
        for(LodTile tile:m.drawTiles)area+=LodSurfaceCut.area(tile);
            for(LodTile tile:m.leaves)if(tile.covered)
                area+=LodWorldBounds.drawArea(tile.level,tile.tx,tile.tz,LodDrawSelection.FULL_DRAW_MASK);
            s.put("distanceMode","full-world");
            s.put("worldPublishedCoverageArea",area);
            s.put("worldCoverageFraction",area/(double)LodWorldBounds.WORLD_AREA);
            s.put("worldFarthestCornerBlocks",LodWorldBounds.farthestCorner(m.camX,m.camZ));
            s.put("worldNearestUncoveredBlocks",m.coverage<LodSettings.radius()?m.coverage:null);
            s.put("worldLinearFogStrength",m.loadingFog.fullWorldLinearStrength(Config.lodLoadingFog,LodSettings.radius()));
            s.put("worldClientSampleMarkers",m.clientSamples.size());
        }
        s.put("qualityVersion",m!=null&&m.flatProfile!=null?"blocky-flat-projection-v5":"blocky-radial-v1");s.put("lodQuality",Config.lodQuality);
        s.put("overviewDetailPolicy",LodOverviewDetail.POLICY);
        s.put("satelliteDetail",Config.lodSatelliteDetail);
        if(m!=null)s.put("overviewLevel",m.overviewLevel);
        s.put("projectionErrorBoundVersion",LodView.ERROR_BOUND_VERSION);
        s.put("coarseSampling","nested-representatives-v1");
        s.put("viewDemandVersion",LodView.DEMAND_VERSION);
        s.put("isolatedDensityChecksPerLevel",LodGenerator.isolatedLevels());
        s.put("isolatedRawSamples",LodGenerator.isolatedRawSamples.get());
        s.put("isolatedRawMismatches",LodGenerator.isolatedRawMismatches.get());
        s.put("cpuDensityFieldsPrepared",LodDensityNoise.preparedFields());
        if(m!=null){s.put("densityWorkerLimit",LodGenerator.sparseLimit(m));s.put("generationQueueLimit",m.generationQueueLimit());}
        if(m!=null){s.put("overviewDetailBlend",m.flatProfile==null?LodOverviewDetail.blend(m.altitudeGap()):0);
            s.put("farSelectionPixelTarget",m.selectionFarQuality>0?LodView.REFERENCE_FOCAL*m.view.scale()/m.selectionFarQuality:0);
            if (LodSettings.fullWorld()) {
                double relief = m.overviewReliefBound();
                s.put("overviewReliefBoundPixels",Double.isFinite(relief)?relief:null);
                s.put("satelliteRingTarget",LodOverviewDetail.satelliteTarget(Config.lodSatelliteDetail,Config.lodQuality));
            }
        }
        s.put("occlusionRefinementPolicy","whole-world-envelope-all-directions-v2");
        s.put("horizonElevationPolicy",TerrainHorizon.JOIN_OCCLUDERS?"overlapping-solid-intervals-v1":"highest-solid-interval");
        s.put("meshHeightSnapshotPolicy",LodMesher.HEIGHT_SNAPSHOT_POLICY);
        s.put("refinementFrontierPolicy","exact-data-no-preview-meshes-v3");
        s.put("loadingPreviewPolicy","complete-distant-terrain-8px-low-zoom-v3");
        s.put("retainedCoverageCellPixels",RETAINED_CELL_PIXELS);
        s.put("retainedPartialCoverageCellPixels",RETAINED_PARTIAL_CELL_PIXELS);
        s.put("retainedCoverageMetric","unzoomed-focal-cell-over-range");
        s.put("coarseRefinementPolicy",FINISH_COARSE_REFINEMENT?"complete-visible-tiles":"progressive-visible-grid");
        s.put("rasterCoarseCanopies",LodDecorator.RASTER_COARSE_CANOPIES);
        s.put("retainedCachePolicy","range-and-pressure-v1");
        if(m!=null){s.put("retainedCacheTileLimit",m.retainedCacheTileLimit);s.put("evictedTiles",m.evictedTiles);s.put("evictedPreviouslyDrawnTiles",m.evictedPreviouslyDrawnTiles);}
        s.put("initialCoverageCellPixels",COVERAGE_TARGET_CELL_PIXELS);
        if(m!=null)s.put("radialSeedCoverage",m.radialSeedCoverage());
        if(m!=null){s.put("loadingCoveragePending",m.loadingCoverage);s.put("loadingCoveragePublished",m.selectedLoadingCoverage);s.put("initialCoverageSeconds",m.initialCoverageSeconds);}
        if(m!=null){int detailed=0;for(LodTile t:m.drawTiles)if(t.vegetation!=null)++detailed;s.put("detailedTreeTiles",detailed);}
        if(m!=null){s.put("horizonCulledTiles",m.statHorizonCulled);s.put("horizonProofs",m.horizonProofs.size());s.put("horizonOpaquePatches",m.horizon.occluders());s.put("horizonBlockedNativeColumns",m.horizonBlockedNativeColumns);}
        if(m!=null){s.put("cacheSnapshotRegionsPending",m.cacheSaves.size()+(m.currentCacheSave==null?0:1));
            s.put("cacheWritesPending",CACHE_WRITES_PENDING.get());s.put("cacheSnapshotMaxMicros",m.maxCacheSnapshotMicros);
            s.put("cacheRegionsRead",m.cacheRegionsRead);s.put("cacheTilesRead",m.cacheTilesRead);}
        s.put("projectionDetailScale",m==null?1:m.view.scale());s.put("zoom",LodZoom.magnification());
        if(m!=null&&m.radialSeedCoverage()){
            s.put("zoomDetailLimit",m.selectedZoomDetailLimit);
            s.put("directZoomSamples",m.directZoomSamples);
            if(Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY){
                s.putAll(aimStatistics());
                s.put("cutBackingBytes",m.gpu.cutBackingBytes);
                s.put("cutRimQuads",m.gpu.cutRimQuads);
            }
            s.put("terrainZoomTarget",terrainZoomTarget(m.view));
            s.put("zoomRefinementPending",m.zoomRefinementPending());
            s.put("finalZoomTileRequests",m.finalZoomTileRequests);
            s.put("visibleZoomGroups", m.visibleZoomGroups);
            s.put("pendingZoomGroups", m.pendingZoomGroups);
            s.put("localZoomBranches", LOCAL_ZOOM_BRANCHES);
            s.put("earlyZoomAdvances", m.earlyZoomAdvances);
            s.put("lastEarlyZoomFrom", m.lastEarlyZoomFrom);
            s.put("lastEarlyZoomPending", m.lastEarlyZoomPending);
            s.put("lastEarlyZoomTotal", m.lastEarlyZoomTotal);
            s.put("lastEarlyZoomSeconds", m.lastEarlyZoomSeconds);
            s.put("zoomReadinessSkippedDemands", m.zoomReadinessSkippedDemands);
            s.put("localZoomPendingTiles", m.zoomBranchWork.size());
            s.put("localZoomDrawnFinalGroups", m.publishedFinalZoomBranches);
            s.put("firstLocalFinalGroupSeconds", m.firstLocalFinalGroupSeconds);
            s.put("firstLocalFinalTile", m.firstLocalFinalTile);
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
        s.put("tileBatchSamples",LodGenerator.tileBatchSamples.get());
        s.put("gpuRawSamples",LodGenerator.gpuRawSamples.get());s.put("gpuRawFallbacks",LodGenerator.gpuRawFallbacks.get());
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
        if(m!=null){s.put("nativeFringeOnLod",m.heldNativeColumns.size());s.put("clientSurfaceRefreshes",m.clientRefreshes);s.put("furthestVisibleTileBlocks",m.statFurthestVisible);
            s.put("nativeColumnGrid",NATIVE_COLUMN_GRID);s.put("nativeColumnGridOverflow",NATIVE_COLUMN_GRID&&m.nativeColumnGrid.hasOverflow());
            if(NATIVE_COLUMN_GRID)s.put("nativeColumnGridReplacements",m.nativeColumnGrid.replacements);}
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
            s.put("anvilIndexedFiles",m.savedRegions.indexedFiles());
            s.put("anvilIndexedMisses",m.savedRegions.indexedMisses());
            s.put("anvilCachedMisses",m.savedRegions.cachedMisses());
            s.put("indexedSeedDispatches",m.indexedSeedDispatches);
        }
        if(m!=null){
            s.put("neighborInvalidationSignals",m.store.neighborInvalidationSignals);
            s.put("neighborInvalidationPasses",m.store.neighborInvalidationPasses);
        }
        if(m!=null){s.put("indexedQuads",m.gpu.indexed());s.put("gpuIndexBytes",m.gpu.indexBytes());s.put("gpuCommandBytes",m.gpu.commandBytes());s.put("commandBuilds",m.gpu.commandBuilds);s.put("commandReuses",m.gpu.commandReuses);s.put("commandRegionReuses",m.gpu.commandRegionReuses);s.put("commandRegionScans",m.gpu.commandRegionScans);s.put("commandRegionIntersections",m.gpu.commandRegionIntersections);s.put("intersectFaceRegions",LodGpu.INTERSECT_FACE_REGIONS);s.put("compactions",m.gpu.compactions);s.put("meshFailures",m.statMeshFailures);}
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
        result.put("drawTiles",draws);
        if(LodSettings.fullWorld()){
            // Native-covered leaves also contribute to the published footprint.
            // Keep their extents separate from the retained LOD draw masks.
            List<long[]> nativeCovered=new ArrayList<>();
            for(LodTile tile:m.leaves)if(tile.covered){
                int size=tileSizeBlocks(tile.level);
                nativeCovered.add(new long[]{tile.tx*(long)size,tile.tz*(long)size,size});
            }
            result.put("nativeCoveredTiles",nativeCovered);
        }
        return result;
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
                int cx=sampleChunk(t,t.tx,i&15),cz=sampleChunk(t,t.tz,i>>4);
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
        LodManager m=instance;
        if(m!=null&&c.worldObj==m.world&&!c.isEmpty()&&LodHooks.version(c)!=0&&LodColors.isReady()
                &&(!m.canGenerate||!TeleportTransition.skipDepartedChunk(c.xPosition,c.zPosition)))m.captureClientSample(c);
    }

    public static boolean landingFrameReady() {
        LodManager m=instance;
        if (m==null || !Config.lodEnabled || !m.canGenerate || m.gpuFailed) return true;
        if (m.frameDrawn && !m.awaitingJumpSelection && m.coverage>=Math.min(256,LodSettings.radius())) return true;
        Minecraft mc=Minecraft.getMinecraft();
        int x=(int)Math.floor(mc.thePlayer.posX), z=(int)Math.floor(mc.thePlayer.posZ);
        Chunk landing=m.world.getChunkFromChunkCoords(x>>4,z>>4);
        return !landing.isEmpty() && Math.abs(mc.thePlayer.posY-landing.getHeightValue(x&15,z&15))<256
                && ((LodHooks.RenderView)mc.renderGlobal).claritas$drawableColumn(landing);
    }
    /** A distant orbital view does not depend on the native chunk directly below
     * the player. Require published destination coverage and real submissions this
     * frame, not a timeout, a stale view, or the fact that a renderer exists. */
    public static boolean orbitalLandingDrawn(Minecraft mc){
        LodManager m=instance;
        if(m==null||mc.thePlayer==null||mc.theWorld!=m.world||!Config.lodEnabled||!m.gpuReady||m.gpuFailed
                ||!m.frameDrawn||m.awaitingJumpSelection||!m.haveCameraSample||!m.useFlatOverheadLod()
                ||mc.thePlayer.posY<65536||m.coverage<LodSettings.radius())return false;
        if(Math.abs(m.lastSelectX-mc.thePlayer.posX)>=32||Math.abs(m.lastSelectZ-mc.thePlayer.posZ)>=32
                ||Math.abs(m.lastSelectY-mc.thePlayer.posY)>=32)return false;
        return m.gpu.submittedVertices>0 || (!m.drawTiles.isEmpty() && m.visible.isEmpty());
    }
    public static void prepareNativeMask() {
        LodManager m=instance;if(m==null||!Config.lodEnabled)return;
        Minecraft mc=Minecraft.getMinecraft();int cx=(int)Math.floor(mc.renderViewEntity.posX)>>4,cz=(int)Math.floor(mc.renderViewEntity.posZ)>>4;
        long revision=LodHooks.terrainRevision+LodHooks.clientDataRevision;
        boolean flatOverhead=m.useFlatOverheadLod();
        if(revision==m.maskRevision&&cx==m.maskCameraX&&cz==m.maskCameraZ&&flatOverhead==m.maskFlatOverhead)return;
        m.maskCameraX=cx;m.maskCameraZ=cz;m.maskFlatOverhead=flatOverhead;beginFrameMask();
        long maskStart=LodWorkTrace.begin();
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
            if(NATIVE_COLUMN_GRID)m.nativeColumnGrid.replace(present,cx,cz);
            ++m.nativeOwnershipRevision;
            ++LodHooks.terrainRevision;
        }
        m.maskRevision=LodHooks.terrainRevision+LodHooks.clientDataRevision;
        LodWorkTrace.end(LodWorkTrace.Op.MASK,maskStart);
    }
    private static LodManager instance;
    /** Debug: keep everything (incl. the pushed-out fog) but don't draw LOD terrain. */
    private static final boolean DEBUG_NO_DRAW = Boolean.getBoolean("neodymium.lod.debugNoDraw");
    private static final AtomicInteger EPOCHS = new AtomicInteger();

    private static final long SELECT_INTERVAL_MS = 400;
    private static final boolean SLICED_SELECTION=Boolean.parseBoolean(System.getProperty("neodymium.lod.slicedSelection","true"));
    private static final long FRAME_WORK_BUDGET_NANOS=Math.max(500,Math.min(4500,Integer.getInteger("neodymium.lod.frameWorkBudgetMicros",4500)))*1000L;
    private long workLimit(long original){
        long base=original*LodLoading.frameBudget(FRAME_WORK_BUDGET_NANOS)/4_500_000L;
        return Math.min(interFrameWorkLimit,base+(extraAimWork?Math.min(900_000L,base/4):0));
    }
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
    private static final int MAX_MESH_OUTSTANDING = 128;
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
    private static final boolean DIRECT_INDEXED_SEEDS =
            Boolean.parseBoolean(System.getProperty("neodymium.lod.directIndexedSeeds", "true"));
    private long indexedSeedDispatches;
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
    private final LodFirstArrivals mainQueue=new LodFirstArrivals();
    private final ArrayDeque<RegionSave> cacheSaves=new ArrayDeque<>();
    private final Set<LodStore.Region> cacheSaveQueued=Collections.newSetFromMap(new IdentityHashMap<>());
    private RegionSave currentCacheSave;
    private double maxCacheSnapshotMicros;
    private long cacheRegionsRead, cacheTilesRead;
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
    /** tile key -> time tile-batch dispatched (ms). */
    private final LodLongMap<Long> pendingTileBatches = new LodLongMap<>();
    private final LinkedHashSet<Long> dirtyClientChunks = new LinkedHashSet<>();
    private final LodLongSet clientSamples = new LodLongSet();
    private final LodClientSampleCache clientSampleCache=new LodClientSampleCache(4096);
    private long clientSampleReplays;
    private final LodLongMap<short[]> clientSurfaceBottom = new LodLongMap<>();
    private final LodLongSet heldNativeColumns = new LodLongSet();
    private final LodLongMap<Chunk> nativeOwners=new LodLongMap<>();
    private LodLongSet nativeDrawColumns=new LodLongSet();
    private static final boolean NATIVE_COLUMN_GRID=Boolean.getBoolean("neodymium.lod.nativeColumnGrid");
    private final LodNativeColumnGrid nativeColumnGrid=NATIVE_COLUMN_GRID?new LodNativeColumnGrid():null;
    private LodLongSet nativeMaskScratch=new LodLongSet();
    private LodLongSet drawTileKeys = new LodLongSet();
    private LodLongSet splitTiles = new LodLongSet();
    private LodLongSet blockedRefinement = new LodLongSet();
    private LodLongSet loadingMeshTiles=new LodLongSet();
    private List<LodTile> loadingPreviewWork=new ArrayList<>();
    private List<LodTile> meshScanPreviews;
    private static final int COVERAGE_TARGET_CELL_PIXELS=8;
    private static final int RETAINED_CELL_PIXELS=16;
    private static final int RETAINED_PARTIAL_CELL_PIXELS=18;
    private static final boolean FINISH_COARSE_REFINEMENT=Boolean.getBoolean("neodymium.lod.finishCoarseRefinement");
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
        LodManager manager=instance;
        if(!Config.lodEnabled||manager==null)return true;
        return NATIVE_COLUMN_GRID?manager.nativeColumnGrid.contains(cx,cz):manager.nativeDrawColumns.contains(chunkKey(cx,cz));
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
    private static final boolean PARTIAL_HORIZON_PROOFS=Boolean.getBoolean("neodymium.lod.partialHorizonProofs");
    private static final boolean MOTION_HORIZON_PROOFS=Boolean.getBoolean("neodymium.lod.motionHorizonProofs");
    private long horizonNativeRevision=Long.MIN_VALUE;
    private float horizonRealFar;
    private int horizonBlockedNativeColumns;
    private record HorizonProof(Chunk chunk,long revision,int dataVersion,int low,int[] tops,int maxTop,Object identity) {
        HorizonProof(Chunk chunk,long revision,int dataVersion,int low,int[] tops) {
            this(chunk,revision,dataVersion,low,tops,maxTop(low,tops),new Object());
        }
        private static int maxTop(int low,int[] tops) {
            int high=low;
            for (int top : tops) high=Math.max(high,top);
            return high;
        }
    }
    private record HorizonDrawSource(long key,Object proofIdentity) {}
    private final LodLongMap<HorizonProof> horizonProofs=new LodLongMap<>();
    private final LodLongSet horizonColumns=new LodLongSet();
    private final ArrayList<HorizonDrawSource> horizonDrawSources=new ArrayList<>();
    private final BitSet horizonUsedSources=new BitSet(), horizonReadySources=new BitSet();
    private int statHorizonCulled;
    private long horizonQueriesBuilt,horizonQueryCacheHits,horizonQueriesDeferred;
    private long horizonDrawReadyFrames,horizonDrawBlockedFrames,horizonProofsRetired;
    private long horizonDrawPartialFrames,horizonDrawProvenTilesTotal,horizonDrawExpandedFrames;
    private long clientBlockEditEvents,horizonInvalidationEvents;
    private long selectedViewRevision=-1;
    private final Matrix4f mvMat = new Matrix4f(), projMat = new Matrix4f(), mvpMat = new Matrix4f();
    private final FloatBuffer fogColorBuf = BufferUtils.createFloatBuffer(16);
    private final float[] fogColor = new float[4];

    private double camX, camY, camZ;
    private double horizonStepX,horizonStepZ;
    private boolean haveCameraSample;
    private boolean awaitingJumpSelection;
    private double globeHorizon;
    private double selectedGlobeHorizon, selectedGlobeScale;
    private boolean selectedGlobeReady;
    private int globeDetailTier = 1, selectedGlobeDetailTier = 1;
    private long globeReadySince;
    private double firstFineGlobeSeconds = -1;
    private static final boolean STABLE_GLOBE_DETAIL =
            Boolean.parseBoolean(System.getProperty("neodymium.lod.stableGlobeDetail", "true"));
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
        LodHorizonFocus.Plan p=aimPlan;
        for(int l=0;l<=MAX_LEVEL;++l)if(selected.contains(tileKey(l,cx>>l,cz>>l)))
            return p==null?l:p.finer(cx,cz,l);
        return p==null?-1:p.finer(cx,cz,-1);
    }
    boolean sparseAtLevel(int level){return level>=3 || generationHeight>512 && level>=2;}
    boolean highAltitude(){return generationHeight>512;}
    int generationQueueLimit(){return highAltitude()?1024:hasActiveAim()?512:MAX_GEN_OUTSTANDING;}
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
    // Lazily populated only on a rejected write. Do not mark stale geometry as a
    // successful new version, or hot-loop a reproducible failure every frame.
    private record UploadRetry(int version,int failures,long afterMs){}
    private java.util.WeakHashMap<LodTile,UploadRetry> uploadRetries;
    enum UploadOutcome { PUBLISHED, DEFERRED, REJECTED }
    private void forgetUploadFault(LodTile t){
        uploadRetries.remove(t);if(uploadRetries.isEmpty())uploadRetries=null;
    }
    long retryUploadAfter(LodTile t){
        if(uploadRetries==null)return 0;
        UploadRetry retry=uploadRetries.get(t);if(retry==null)return 0;
        if(retry.version==t.meshInputVersion)return retry.afterMs;
        forgetUploadFault(t);return 0;
    }
    UploadOutcome attemptMeshUpload(LodTile t,LodMesher.Result res){
        try{
            if(!gpu.upload(t,res))return UploadOutcome.DEFERRED;
            if(uploadRetries!=null&&res.version==t.meshInputVersion)forgetUploadFault(t);
            return UploadOutcome.PUBLISHED;
        }
        catch(LodGpu.UploadFault error){return noteRejectedUpload(t,res,error);}
        catch(RuntimeException unexpected){t.meshPending=false;throw unexpected;}
    }
    private UploadOutcome noteRejectedUpload(LodTile t,LodMesher.Result res,LodGpu.UploadFault error){
        ++statMeshFailures;t.meshPending=false;
        if(error.fatal||error.getSuppressed().length!=0)throw error;
        String disposition="stale input; no retry for this result";
        if(t.meshInputVersion==res.version){
            if(uploadRetries==null)uploadRetries=new java.util.WeakHashMap<>();
            UploadRetry prior=uploadRetries.get(t);
            int failures=(prior!=null&&prior.version==res.version?prior.failures:0)+1;
            long delay=!error.mayRecover||failures>2?0:failures==1?MESH_REBUILD_MIN_MS:4*MESH_REBUILD_MIN_MS;
            uploadRetries.put(t,new UploadRetry(res.version,failures,delay==0?Long.MAX_VALUE:System.currentTimeMillis()+delay));
            disposition=delay==0?"waiting for new input":"fresh retry no sooner than "+delay+" ms";
        }
        wakeMeshRequests();
        System.err.println("[Renderer GPU] Kept the previous publication for tile "+t.key+"; rejected version "+res.version+" ("+disposition+"): "+error.getMessage());
        return UploadOutcome.REJECTED;
    }
    private final int[] statLeavesPerLevel = new int[MAX_LEVEL + 1];

    private LodManager(World world, File cacheDir, File saveDir, LodVisitedRegions visited, boolean canGenerate,WorldInfo terrainInfo) {
        LodWorkTrace.reset();
        makamys.neodymium.renderer.NativeWorkTrace.reset();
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
        this.store = new LodStore(this::loadRegion, flatProfile!=null,true);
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
        int cores=Runtime.getRuntime().availableProcessors(),normal=Math.max(1,Math.min(4,cores/3));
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
        LodLoading.applyWorkers();
        if(instance!=null){
            if(Config.lodDistance>instance.observedLodDistance)instance.loadingCoverage=true;
            instance.observedLodDistance=Config.lodDistance;
            instance.selectionBuild=null;instance.lastSelectMs=0;instance.maskRevision=Long.MIN_VALUE;instance.splitTiles.clear();instance.blockedRefinement.clear();
            instance.resetAim();
            instance.beginOverview();
        }
    }

    public static boolean isActive() {
        return instance != null && Config.lodEnabled;
    }

    public static ChunkCoordinates pickTerrain(World world, Vec3 eye, Vec3 look) {
        LodManager manager = instance;
        if (manager == null || manager.world != world || !Config.lodEnabled) return null;
        return new LodTerrainPick(eye, look).pick(manager.visible);
    }

    public static boolean usefulCoverageReady(){
        LodManager m=instance;
        return m!=null&&Config.lodEnabled&&m.initialCoverageSeconds>=0&&!m.loadingCoverage;
    }

    private boolean radialSeedCoverage(){
        return (SLICED_SELECTION||LodSettings.fullWorld())&&flatProfile==null&&canGenerate&&Config.lodGenerate;
    }

    private static int sampleChunk(LodTile tile,int coordinate,int cell){
        return tile.worldEdge?LodWorldBounds.representative(tile.level,coordinate,cell)
                :coarseSampleChunk(tile.level,coordinate,cell);
    }

    private static double terrainZoomTarget(LodView lens){
        return LodZoomViewTiers.target(lens.magnification(),HALF_TERRAIN_ZOOM);
    }

    private boolean zoomRefinementPending(){
        return radialSeedCoverage()&&(zoomDetailLimit!=selectedZoomDetailLimit||terrainZoomTarget(view)>zoomDetailLimit);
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
        TeleportTransition.reset();
        SavedEntityProxies.reset();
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
        File cache = null;
        if (Config.lodDiskCache) {
            File root = new File(mc.mcDataDir, "neodymium-lod");
            if (Boolean.getBoolean("btw.benchmark.auto")) {
                String namespace = System.getProperty("btw.benchmark.visualCacheNamespace");
                if (namespace != null) root = new File(root, "benchmark-" + sanitize(namespace));
            }
            cache = new File(root, key + File.separator + "DIM" + newWorld.provider.dimensionId);
        }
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
            LodWorkTrace.startFrame();
            instance.frameWorkNanos=0;instance.nativeFrameWorkNanos=0;
            instance.store.beginRims(instance.aimPlan!=null
                    &&Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY?140_000L:0);
            if(instance.aimPlan!=null || instance.extraAimWork)instance.updateAimBudget(System.nanoTime());
            if(Config.lodLoadingFog)instance.advanceLoadingFog();
        }
        // onFrameStart has two render callers; dispatch compute only once per actual client frame.
        if(LodGpuNoise.ENABLED){long elapsed=LodGpuNoise.pump();if(instance!=null)instance.frameWorkNanos+=elapsed;}
    }
    public static void finishClientWorkDiagnostics(){ LodWorkTrace.finishFrame(); }
    public static void benchmarkFrameCosts(StringBuilder csv,boolean heading){
        LodWorkTrace.frameCosts(csv,heading);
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
            LodWorkTrace.end(LodWorkTrace.Op.TICK,t0);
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
        boolean fullWorld=LodSettings.fullWorld();
        float frontier=fullWorld||radialSeedCoverage()||moved?coverage:visibleFogCoverage;
        float radius=LodSettings.radius();
        if(lastSelectMs!=0&&(camX!=lastSelectX||camZ!=lastSelectZ))
            frontier=LodLoadingFog.movedFrontier(frontier,radius,fullWorld,camX-lastSelectX,camZ-lastSelectZ);
        loadingFog.advance(System.nanoTime(),radius,frontier,nativeFogExtent,fullWorld);
    }

    // ------------------------------------------------------------------------------------------------
    // Data flow
    // ------------------------------------------------------------------------------------------------

    /** Hands a finished sample (or null = unavailable) from any thread to the client thread. */
    void offerSample(LodSample s, long chunkKey, int sampleEpoch) {
        offerSample(s, chunkKey, sampleEpoch, null);
    }

    void offerSample(LodSample s, long chunkKey, int sampleEpoch, LodVisitedRegions unvisited) {
        offerSample(s,chunkKey,sampleEpoch,unvisited,null);
    }

    // Only a validated, decorated, generated one-block input may take
    // this path. The worker prepares colors and the exact reduction
    // pyramid, never the mutable store, adjacent joins or GPU state.
    LodSparseReduction.Result prepareContact(LodSample sample){
        LodHorizonFocus.Plan p=aimPlan;
        if(p==null||sample.minLevel!=0||!p.firstSource(sample.chunkX,sample.chunkZ,System.nanoTime()))
            return null;
        return reduceAimedSparse(sample);
    }

    LodSparseReduction.Result reduceAimedSparse(LodSample sample){
        if(aimPlan==null||aimWorkerReductionFailed||!LodColors.isReady())return null;
        try{
            return LodSparseReduction.reduce(sample);
        }catch(RuntimeException problem){
            // The immutable input can still use the regular client path.
            aimWorkerReductionFailed=true;
            System.err.println("[Claritas] Disabling worker reduction: "+problem.getClass().getName());
            return null;
        }
    }

    void offerSample(LodSample s,long chunkKey,int sampleEpoch,LodVisitedRegions unvisited,
                     LodSparseReduction.Result reduction){
        if (sampleEpoch != epoch) {LodSample.recycle(s);return;}
        Runnable apply=() -> {
            try {
            int cx = chunkKeyX(chunkKey), cz = chunkKeyZ(chunkKey);
            int desired=generationLevel(cx,cz);
            if (desired < 0 || unvisited != null && unvisited.mightHaveLoaded(cx, cz)) {
                // A visit after admission must return through the saved/native lookup.
                requested.remove(chunkKey);
                return;
            }
            flatPending.remove(chunkKey);
            if (s != null) {
                requested.remove(chunkKey);
                LodAimTrace.Sample trace=LodAimTrace.sample(chunkKey);
                if(trace!=null)trace.applied=trace.time();
                applySample(s,desired,reduction);
                if(trace!=null)trace.done=trace.time();
            } else {
                requested.put(chunkKey, -(System.currentTimeMillis() + 600_000));
            }
            } finally {LodSample.recycle(s);}
        };
        // Arrival priority is not source authority. Only completed
        // generated inputs are moved. The sparse bridge path needs
        // a validated unvisited miss and an exact worker reduction.
        // The normal application guards above still run on the owner.
        LodHorizonFocus.Plan plan=aimPlan;
        if(plan!=null&&s!=null&&s.minLevel==0&&s.source==LodSample.SOURCE_GENERATED
                &&(reduction==null||reduction.level==0&&reduction.source==s)
                &&plan.firstSource(s.chunkX,s.chunkZ,System.nanoTime()))
            mainQueue.first(apply);
        else if(plan!=null&&unvisited!=null&&s!=null&&s.minLevel==3
                &&s.source==LodSample.SOURCE_GENERATED&&reduction!=null&&reduction.level==3
                &&reduction.source==s&&plan.bridgeSource(s.chunkX,s.chunkZ,System.nanoTime()))
            mainQueue.support(apply);
        else mainQueue.add(apply);
    }
    void cancelSample(long key,int sampleEpoch){if(sampleEpoch==epoch)mainQueue.add(()->requested.remove(key));}

    boolean tileUnvisited(int level, int tx, int tz) {
        return savedRegions != null && savedRegions.indexedUnvisitedTile(level, tx, tz);
    }

    void cancelTileBatch(long tileKey, int batchEpoch) {
        if (batchEpoch == epoch) mainQueue.add(() -> pendingTileBatches.remove(tileKey));
    }

    void offerTileBatch(LodTileBatch.Result result, long tileKey, int batchEpoch, LodVisitedRegions unvisited) {
        if (batchEpoch != epoch) return;
        Runnable apply = () -> {
            pendingTileBatches.remove(tileKey);
            if (unvisited != null && !tileUnvisited(result.level, result.tx, result.tz)) return;
            if (!LodColors.isReady()) LodColors.ensureBuilt();
            if (store.applyTileBatch(result, System.currentTimeMillis())) {
                selectionDirty = true;
                wakeMeshRequests();
                statSamplesApplied += result.count;
            }
        };
        LodHorizonFocus.Plan plan = aimPlan;
        if (plan != null && plan.keys.contains(tileKey)) mainQueue.support(apply);
        else mainQueue.add(apply);
    }

    private int tryRequestTileBatch(LodTile t, long now) {
        if (t.level < 3 || t.worldEdge || flatProfile != null || !canGenerate || !Config.lodGenerate
                || !DIRECT_INDEXED_SEEDS || savedRegions == null) return 0;
        Long pendingSince = pendingTileBatches.get(t.key);
        if (pendingSince != null) {
            if (now - pendingSince < 30_000L) return 1;
            pendingTileBatches.remove(t.key);
        }
        if (!savedRegions.indexedUnvisitedTile(t.level, t.tx, t.tz)) return 0;
        int status = LodGenerator.tryTileBatch(this, t, epoch, savedRegions.visitedRegions());
        if (status != 2) return status;
        pendingTileBatches.put(t.key, now);
        ++indexedSeedDispatches;
        return 2;
    }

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
        long start=LodWorkTrace.begin();
        try{captureClientSampleImpl(chunk);}finally{LodWorkTrace.end(LodWorkTrace.Op.CLIENT_SNAPSHOT,start);}
    }
    private void captureClientSampleImpl(Chunk chunk){
        applySample(LodSampler.sample(chunk,LodSample.SOURCE_CLIENT,flatBaseHeight()));
    }

    private final int[] sampleColors=new int[256],sampleAux=new int[256],sampleGroundColors=new int[256];
    private final short[] sampleTop=new short[256],sampleSide=new short[256],sampleGround=new short[256];

    private void applySample(LodSample s) {
        applySample(s,-1,null);
    }
    private void applySample(LodSample s,int desired,LodSparseReduction.Result reduction){
        long start=LodWorkTrace.begin();
        try{applySampleImpl(s,desired,reduction);}finally{LodWorkTrace.end(LodWorkTrace.Op.SAMPLE,start);}
    }
    private void applySampleImpl(LodSample s,int desired,LodSparseReduction.Result reduction) {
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
        int minLevel = 0;
        if (s.source != LodSample.SOURCE_CLIENT && flatProfile==null) {
            // Far-away samples only matter for the coarse levels displayed there.
            // Forced handoff bands can be finer than the distance-only rule,
            // particularly on Low. Populate the actual selected leaf or it will
            // request the same chunk forever without ever becoming complete.
            minLevel = Math.max(0,(desired>=0?desired:generationLevel(s.chunkX,s.chunkZ))-1);
        }
        minLevel=Math.max(minLevel,s.minLevel);
        if(reduction!=null&&aimPlan!=null&&store.applyReduction(s,minLevel,System.currentTimeMillis(),reduction)){
            ++aimWorkerReductions;
            if(reduction.level==0)++preparedContacts;
            if(reduction.quadrants)++aimQuadrantSamples;
        }else{
            boolean uniform=s.minLevel>=4&&s.uniformSurface();
            boolean quadrants=aimPlan!=null&&s.uniformQuadrants();
            if(quadrants)++aimQuadrantSamples;
            LodSparseReduction.resolve(s,sampleColors,sampleAux,sampleTop,sampleSide,sampleGround,sampleGroundColors,uniform,quadrants);
            store.applySample(s,sampleColors,sampleAux,sampleTop,sampleSide,sampleGround,sampleGroundColors,
                    minLevel,System.currentTimeMillis(),uniform,quadrants);
        }
        if(minLevel==0&&aimPlan!=null)contactStream.offer(tileKey(0,s.chunkX,s.chunkZ));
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
        boolean first=r.level==0&&aimWaves.openingRaw(System.nanoTime());
        submitIO(0, () -> {
            List<LodRegionIO.TileData> data;
            try {
                data = LodRegionIO.read(dir, r.level, r.rx, r.rz, saveDir!=null);
            } catch (Exception e) {
                System.out.println("[Neodymium LOD] Failed to read " + LodRegionIO.fileFor(dir, r.level, r.rx, r.rz) + ": " + e);
                data = Collections.emptyList();
            }
            List<LodRegionIO.TileData> result = data;
            Runnable merge=() -> {
                if (store.regions.get(r.key) == r){
                    store.mergeLoaded(r, result, System.currentTimeMillis());
                    if(r.level==0&&aimPlan!=null&&!result.isEmpty())
                        for(LodTile t:r.tiles)contactStream.offer(t.key);
                    if (!result.isEmpty()) {
                        ++cacheRegionsRead;
                        cacheTilesRead += result.size();
                    }
                    selectionDirty=true;
                    wakeMeshRequests();
                }
            };
            // Only completed *empty* region callbacks take this lane.
            // The store's identity check remains on the owner; no cache
            // hit, edit or partial payload is guessed or bypassed.
            if(first&&result.isEmpty())mainQueue.first(merge);
            else mainQueue.add(merge);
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
        if(!LodWorldBounds.insideChunk(cx,cz))return;
        long key = chunkKey(cx, cz);
        requested.put(key, System.currentTimeMillis());
        if (saveDir == null) {
            // Multiplayer: we only know what the client has seen.
            requested.put(key, -(System.currentTimeMillis() + 600_000));
            return;
        }
        int myEpoch = epoch;
        boolean gen = flatProfile==null && canGenerate && Config.lodGenerate;
        if (DIRECT_INDEXED_SEEDS && gen && (loadingCoverage || LodLoading.turbo() || hasActiveAim() && aimedSource(cx, cz))
                && savedRegions.indexedUnvisitedMiss(cx, cz)
                && LodGenerator.tryIndexedSeed(key, myEpoch)) {
            ++indexedSeedDispatches;
            return;
        }
        ioOutstanding.incrementAndGet();
        submitIO(10 + priority, () -> {
            try {
                LodAimTrace.Sample trace=LodAimTrace.sample(key);
                if(trace!=null)trace.io=trace.time();
                LodSample s = readSavedChunk(cx, cz);
                if(trace!=null){trace.read=trace.time();trace.saved=s!=null;}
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
        boolean longJump = haveCameraSample && Math.max(Math.abs(mc.renderViewEntity.posY - camY),
                Math.max(Math.abs(mc.renderViewEntity.posX - camX), Math.abs(mc.renderViewEntity.posZ - camZ))) >= 1024;
        if (MOTION_HORIZON_PROOFS) {
            if (haveCameraSample && !longJump) {
                horizonStepX=mc.renderViewEntity.posX-camX;
                horizonStepZ=mc.renderViewEntity.posZ-camZ;
            } else {
                horizonStepX = horizonStepZ = 0;
            }
        }
        haveCameraSample = true;
        camX = mc.renderViewEntity.posX;
        camY = mc.renderViewEntity.posY;
        camZ = mc.renderViewEntity.posZ;
        generationCenterX=(int)Math.floor(camX/16);generationCenterZ=(int)Math.floor(camZ/16);
        if (longJump) {
            // Existing meshes can still cover the new view. Stop generating for
            // the old one while the replacement selection is built privately.
            generationLeaves = new LodLongSet();
            resetAim();
            selectionBuild = null;
            lastSelectMs = 0;
            lastRefillMs = 0;
            awaitingJumpSelection = true;
        }
        long now = System.currentTimeMillis();

        long workStart=System.nanoTime();
        long deadline = workStart + Math.max(0,Math.min(2_000_000L,workLimit(3_000_000L)-frameWorkNanos));
        drainMainQueue(deadline);

        processDirtyClientChunks(workStart + Math.max(0,workLimit(3_000_000L)-frameWorkNanos));

        generationHeight=altitudeGap();
        if(generationHeight<8192 || loadingCoverage)overviewLevel=0;
        double movedX=Math.abs(camX-lastSelectX),movedY=Math.abs(camY-lastSelectY),movedZ=Math.abs(camZ-lastSelectZ);
        boolean moved = Double.isNaN(lastSelectX) || movedX>24 || movedZ>24 || movedY>8;
        double zoom=LodZoom.magnification();
        globeHorizon = stableGlobeHorizon(zoom);
        if (globeHorizon == 0 || longJump) {
            globeDetailTier = 1;
            globeReadySince = 0;
        } else if (globeDetailTier == 1 && selectedGlobeReady && globeSelectionStillMatches() && !loadingCoverage) {
            if (globeReadySince == 0) globeReadySince = now;
            if (now - globeReadySince >= 1000 && !retainedCachePressure()) globeDetailTier = 2;
        } else {
            globeReadySince = 0;
        }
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
        // Zooming in only narrows the cone. Keep the same stationary aim's
        // wider selection alive through the animation so its ready patches
        // can publish; the next slice still uses the current frustum. Never
        // retain on release, a new aim, a jump, or a changed world policy.
        boolean entering=selectionBuild!=null&&aimPlan!=null&&selectionBuild.aim==aimPlan
                &&LodZoom.requested()>=16&&zoom<LodZoom.requested();
        if(selectionBuild!=null&&(Math.abs(camX-selectionBuild.x)>64||Math.abs(camZ-selectionBuild.z)>64||Math.abs(camY-selectionBuild.y)>128
                || globeChanged(selectionBuild.globe, selectionBuild.y) || selectionBuild.globeTier != globeDetailTier
                ||!entering&&view.scale()>selectionBuild.lens.scale()*2||selectionBuild.lens.scale()>view.scale()*2))selectionBuild=null;
        if (selectionBuild==null&&(lastSelectMs==0 || moved || selectedLoadingCoverage!=loadingCoverage
                || globeChanged(selectedGlobeHorizon,lastSelectY) || selectedGlobeDetailTier!=globeDetailTier
                || selectedViewRevision!=view.revision()&&!globeSelectionStillMatches()
                || selectedZoomDetailLimit!=zoomDetailLimit
                || selectedZoomDetailCapped!=(radialSeedCoverage()&&!loadingCoverage&&terrainZoomTarget(view)>zoomDetailLimit)
                || changed&&now-lastSelectMs>(aimPromotion?40:SELECT_INTERVAL_MS))) {
            long selectStart=System.nanoTime();selectionDirty=false;
            if(aimPromotion){++aimRebuilds;aimPromotion=false;}
            updateAnchor();
            if((SLICED_SELECTION||LodSettings.fullWorld())&&flatProfile==null){
                configureSelection();buildHorizon();selectionBuild=new SelectionBuild(now,terrainRevision);
            }else{
                select(now);
                awaitingJumpSelection = false;
                ++selectionPasses;
                lastSelectMs=now;lastSelectX=camX;lastSelectY=camY;lastSelectZ=camZ;
                selectedViewRevision=view.revision();selectedTerrainRevision=terrainRevision;
                selectedOwnershipRevision=nativeOwnershipRevision;selectedHorizonPolicyRevision=horizonPolicyRevision;selectedNativeCoverageRevision=nativeCoverageRevision;selectedDrawPromotionRevision=drawPromotionRevision;
            }
            LodWorkTrace.end(LodWorkTrace.Op.SELECT,selectStart);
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
        selectionFarQuality=flatProfile!=null?selectionQuality:LodOverviewDetail.quality(
                selectionQuality,altitudeGap(),LodOverviewDetail.satelliteTarget(Config.lodSatelliteDetail,Config.lodQuality));
        double zoom=LodZoom.magnification();
        if(!radialSeedCoverage()&&(flatProfile!=null||(zoom>1.05&&!LodLoadingPriority.lowAltitudeZoom(altitudeGap(),zoom))||selectionFarQuality<=64))loadingCoverage=false;
        if(loadingCoverage)selectionFarQuality=LOADING_COVERAGE_QUALITY;
    }

    /** Arc length to the horizon of the tallest supported terrain shell. */
    private double stableGlobeHorizon(double zoom) {
        if (!STABLE_GLOBE_DETAIL || !LodSettings.fullWorld() || flatProfile != null
                || camY < 8_000_000 || zoom > 1.05) return 0;
        float eyeRadius = WorldCurvature.radiusAtEye(camY);
        if (eyeRadius <= 0) return 0;
        double surface = WorldCurvature.surfaceRadius(eyeRadius, camY);
        double horizonArc = surface * Math.acos((surface + LodView.TERRAIN_TOP) / eyeRadius);
        double legalEdge = LodWorldBounds.END - Math.max(Math.abs(camX), Math.abs(camZ));
        return horizonArc > 0 && horizonArc * 1.04 < legalEdge ? horizonArc * 1.04 : 0;
    }

    private boolean globeSelectionStillMatches() {
        return globeHorizon > 0 && selectedGlobeHorizon == globeHorizon && selectedGlobeScale == view.scale()
                && camX == lastSelectX && camY == lastSelectY && camZ == lastSelectZ;
    }

    private boolean globeChanged(double previous, double previousY) {
        return (previous > 0) != (globeHorizon > 0) || previousY == camY && previous != globeHorizon;
    }

    private double overviewReliefBound() {
        double nearestHeight = Math.max(0, Math.max(camY - LodView.TERRAIN_TOP, -camY));
        return view.reliefDisplacementBound(nearestHeight);
    }

    private void select(long now) {
        retainedDetailStamp=++retainedDetailSequence;
        loadingMeshTiles=new LodLongSet();loadingPreviewWork=new ArrayList<>();
        wakeMeshRequests();activeRegions.clear();buildHorizon();leaves.clear();configureSelection();refinementFrontierPending=false;blockedRefinement.clear();
        Arrays.fill(statLeavesPerLevel, 0);
        double maxDist = Config.lodDistance * 16.0;
        // Keep the original root at ordinary ranges; grow it with the requested
        // extent instead of visiting a quadratic grid of 8192-block roots.
        int top = rootLevel(Config.lodDistance);
        store.maxLevel=top;
        int size = tileSizeBlocks(top);
        int minTx = LodWorldBounds.firstRoot(camX,maxDist,size), maxTx = LodWorldBounds.lastRoot(camX,maxDist,size);
        int minTz = LodWorldBounds.firstRoot(camZ,maxDist,size), maxTz = LodWorldBounds.lastRoot(camZ,maxDist,size);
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
        surfaceBase=null;
        holeDist = visibleHoleDist = maxDist;
        for (int tx = minTx; tx <= maxTx; tx++)
            for (int tz = minTz; tz <= maxTz; tz++)
                drawSelect(top, tx, tz, maxDist, now, false);
        coverage = (float) holeDist;
        visibleFogCoverage=(float)visibleHoleDist;
        drawTileKeys.clear();
        for(LodTile t:drawTiles){
            drawTileKeys.add(t.key);
            t.wasPublished=true;
            if(!t.fullDraw()){
                t.surfaceCut=null;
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
        retainClientSamples(camX,camZ,maxDist);
    }

    private void retainClientSamples(double cameraX,double cameraZ,double radius){
        boolean retireUnbacked=LodSettings.fullWorld();
        clientSamples.removeIf(key->{
            int cx=chunkKeyX(key),cz=chunkKeyZ(key);
            if(Math.abs(cx*16d-cameraX)>radius+512||Math.abs(cz*16d-cameraZ)>radius+512)return true;
            // In Full World the distance test rarely retires departed chunks.
            // Keep authority while the live update, snapshot or fine tile exists.
            return retireUnbacked&&!dirtyClientChunks.contains(key)&&!clientSampleCache.contains(key)
                    &&!store.tiles.containsKey(tileKey(0,cx,cz));
        });
        clientSurfaceBottom.retainKeys(clientSamples);
        clientSampleCache.retainKeys(clientSamples);
    }

    private static final class TileDemand {
        final LodTile tile;final double distance,priority;final boolean focus;
        TileDemand(LodTile tile,double distance,double focus,boolean nearFirst){this.tile=tile;this.distance=distance;this.focus=focus<.18;priority=LodLoadingPriority.priority(distance,focus,nearFirst);}
    }
    private record ZoomCandidate(TileDemand demand,double benefit) {}
    private static final Comparator<ZoomCandidate> ZOOM_BENEFIT=Comparator.comparingDouble(ZoomCandidate::benefit)
            .thenComparingDouble(candidate -> -candidate.demand.priority);
    /** Main-thread work in a private next-selection context. Published lists stay intact until commit. */
    private LodZoomTimeline zoomTimeline;

    public static void sampleZoomTimeline(){
        LodManager m=instance;
        if(m!=null&&m.zoomTimeline!=null)
            m.zoomTimeline.sample(m.zoomRefinementPending(),m.selectedZoomed&&!m.selectedZoomDetailCapped&&visualReady());
    }

    public static void beginZoomTimeline(long start){
        if(instance!=null&&Boolean.getBoolean("neodymium.lod.zoomTimeline"))
            instance.zoomTimeline=new LodZoomTimeline(start);
    }

    public static Map<String,Object> endZoomTimeline(){
        if(instance==null||instance.zoomTimeline==null)return Map.of();
        LodZoomTimeline timeline=instance.zoomTimeline;
        instance.zoomTimeline=null;
        return timeline.summary();
    }

    private final class SelectionBuild {
        final long timelineStart=zoomTimeline==null?0:System.nanoTime();
        int timelineSlices;
        final boolean coveragePass=loadingCoverage;
        final boolean radialCoverage=coveragePass&&radialSeedCoverage();
        final int stage=coveragePass||view.magnification()>1.05?0:overviewLevel;
        boolean heldForOverview;
        final double x=camX,y=camY,z=camZ,radius=Config.lodDistance*16d;
        final double globe = globeHorizon;
        final int globeTier = globeDetailTier;
        final boolean clipWorld=LodWorldBounds.touchesBoundary(x,z,radius);
        final double quality=selectionQuality,farQuality=selectionFarQuality,one=nearOne,two=nearTwo,four=nearFour;
        final long nativeRevision,viewRevision=view.revision();
        final long ownershipRevision=nativeOwnershipRevision,policyRevision=horizonPolicyRevision,coverageRevision=nativeCoverageRevision,promotionRevision=drawPromotionRevision;
        final LodView lens=new LodView(view);
        final int zoomLimit=zoomDetailLimit;
        final double zoomTarget=terrainZoomTarget(lens);
        final boolean moreZoomDetail=!coveragePass&&radialSeedCoverage()&&zoomTarget>zoomLimit;
        final double zoomRefinement=coveragePass||!radialSeedCoverage()?1:LodZoomViewTiers.refinement(lens.magnification(),zoomTarget,zoomLimit);
        final boolean prepareZoomGroups = stage==0 && moreZoomDetail && coverage >= radius
                && x == lastSelectX && y == lastSelectY && z == lastSelectZ;
        final boolean prepareLocalBranches = LOCAL_ZOOM_BRANCHES && prepareZoomGroups && zoomTarget > zoomLimit * 2;
        LodZoomTierReadiness tierReadiness;
        int skippedReadinessDemands;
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
        final LodHorizonFocus.Plan aim=aimPlan;
        final LodLongSet priorBranches=returnBranches;
        LodLongSet aimSplits,aimReplaced;
        final LodLongMap<LodTile[]> zoomGroups = new LodLongMap<>();
        final LodLongSet zoomGroupParents = new LodLongSet(), zoomGroupChildren = new LodLongSet(), drawnZoomGroups = new LodLongSet();
        final List<LodTile> zoomChildren = new ArrayList<>();
        final List<LodTile> branchCandidates = prepareLocalBranches ? new ArrayList<>() : List.of();
        final List<LodTile> branchWork = prepareLocalBranches ? new ArrayList<>() : List.of();
        final List<LodTile> branchNodes = prepareLocalBranches ? new ArrayList<>() : List.of();
        final List<LodTile[]> branchFinalGroups = prepareLocalBranches ? new ArrayList<>() : List.of();
        final PriorityQueue<ZoomCandidate> zoomCandidates=prepareZoomGroups&&VISIBLE_REFINEMENT_ORDER
                ? new PriorityQueue<>(MAX_PENDING_ZOOM_GROUPS*4,ZOOM_BENEFIT) : null;
        List<ZoomCandidate> preferredZoomOrder;
        int preferredZoomCursor;
        int incompleteZoomGroups;
        int branchCursor, branchCount;
        LodTile drawnFinalBranchTile;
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
        final byte[] readyDepth=new byte[128];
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
            top=rootLevel(Config.lodDistance);
            size=tileSizeBlocks(top);store.maxLevel=top;
            if(aim!=null)for(LodTile t:aim.work)regions.add(regionKeyOf(t.level,t.tx,t.tz));
            minTx=LodWorldBounds.firstRoot(x,radius,size);maxTx=LodWorldBounds.lastRoot(x,radius,size);
            minTz=LodWorldBounds.firstRoot(z,radius,size);maxTz=LodWorldBounds.lastRoot(z,radius,size);
            for(int tx=maxTx;tx>=minTx;--tx)for(int tz=maxTz;tz>=minTz;--tz){readyDepth[stackSize]=-1;stack[stackSize++]=tileKey(top,tx,tz);}
        }
        void visitOne(long key,boolean hasPreview,int parentDepth,long now){
            int level=keyLevel(key),tx=keyX(key),tz=keyZ(key),span=tileSizeBlocks(level);
            double distance=distanceToTile(tx,tz,span);
            if(distance>radius)return;
            LodTile existing=store.tiles.get(key);
            int depth=existing!=null&&coverageMeshReady(existing)?0:parentDepth;
            boolean split=shouldSplit(level,tx,tz,distance,coveragePass,zoomRefinement,depth);
            if(split && stage>0 && level<=stage
                    && lens.retainedCellPixels(level,Math.hypot(distance,altitudeGap()))<=COVERAGE_TARGET_CELL_PIXELS){
                // Finish the current world-wide layer before spending its samples
                // on a smaller footprint. Never coarsen the initial radial seed.
                heldForOverview=true;
                splits.remove(key);
                split=false;
            }
            if(split){
                LodTile parent=hasPreview?null:existing;
                if(loadingPreview(parent)||parentDepth>=2&&depth==0&&existing!=null){previews.add(key);hasPreview=true;}
                byte childDepth=depth<0?(byte)-1:(byte)Math.min(4,depth+1);
                for(int a=1;a>=0;--a)for(int b=1;b>=0;--b){
                    previewAncestor[stackSize]=hasPreview;readyDepth[stackSize]=childDepth;stack[stackSize++]=tileKey(level-1,tx*2+a,tz*2+b);
                }
                return;
            }
            LodTile tile=store.getOrCreate(level,tx,tz,now);
            if(tile.known<CELL_COUNT)store.seedFromParent(tile,now);
            LodStore.Region region=store.regions.get(regionKeyOf(level,tx,tz));
            if(region!=null){region.lastUsedMs=now;regions.add(region.key);}
            double height=tile.height[136]>0?tile.height[136]:128;
            double focus = globe > 0 ? (distance <= globe ? 0 : Double.POSITIVE_INFINITY)
                    : lens.focusDistance(tx*(double)span-x,tz*(double)span-z,span,y,height);
            demands.add(new TileDemand(tile,distance,focus,nearFirst));keys.add(key);++levels[level];
        }

        double distanceToTile(int tx,int tz,int span){
            return clipWorld?LodWorldBounds.distance(x,z,tx*(double)span,tz*(double)span,span)
                    :distToSquare(x,z,tx*(double)span,tz*(double)span,span);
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
                    &&(tile.gpuVertexCount==0||drawKeys.contains(tile.key)||drawnZoomGroups.contains(tile.key)
                        ||aimReplaced!=null&&aimReplaced.contains(tile.key))))return true;
            int span=tileSizeBlocks(tile.level);
            return skyline.matches(x,y,z)&&skyline.hidden(tile.tx*(double)span,tile.tz*(double)span,span,0,320);
        }
        void orderZoomGroup(TileDemand demand,long now) {
            LodTile parent=demand.tile;
            if(zoomCandidates==null||zoomPromotionParents.contains(parent.key)||incompleteZoomGroups<MAX_PENDING_ZOOM_GROUPS/4){
                prepareZoomGroup(demand,now);
                return;
            }
            if(parent.level==0||!Double.isFinite(demand.priority)||blocked.contains(parent.key)
                    ||!coverageMeshReady(parent)||!drawTileKeys.contains(parent.key))return;
            int span=tileSizeBlocks(parent.level);
            double area=lens.refinementArea(parent.tx*(double)span-x,parent.tz*(double)span-z,span,y,parent.meshMinY,parent.meshMaxY);
            if(!(area>0))return;
            double benefit=area/(256+parent.gpuVertexCount*.25);
            if(refinedZoomNeighbor(parent))benefit*=1.25;
            ZoomCandidate worst=zoomCandidates.peek();
            if(zoomCandidates.size()==MAX_PENDING_ZOOM_GROUPS*4){
                if(benefit<worst.benefit||benefit==worst.benefit&&demand.priority>=worst.demand.priority)return;
                zoomCandidates.remove();
            }
            zoomCandidates.add(new ZoomCandidate(demand,benefit));
        }

        boolean refinedZoomNeighbor(LodTile tile){
            return refinedZoomNeighbor(tile.level,tile.tx-1,tile.tz)||refinedZoomNeighbor(tile.level,tile.tx+1,tile.tz)
                    ||refinedZoomNeighbor(tile.level,tile.tx,tile.tz-1)||refinedZoomNeighbor(tile.level,tile.tx,tile.tz+1);
        }

        boolean refinedZoomNeighbor(int level,int tx,int tz){
            long key=tileKey(level,tx,tz);
            return zoomPromotionParents.contains(key)&&!drawTileKeys.contains(key);
        }

        void prepareZoomGroup(TileDemand demand, long now) {
            LodTile parent = demand.tile;
            if (!Double.isFinite(demand.priority) || !zoomParentReady(parent)) return;
            boolean full = incompleteZoomGroups >= MAX_PENDING_ZOOM_GROUPS;
            if (full && !zoomPromotionParents.contains(parent.key)) return;
            if (!wantsZoomChildren(parent, demand.distance, zoomLimit)) return;
            LodTile[] children = prepareZoomChildren(parent, now, false);
            if (prepareLocalBranches && children != null && zoomSiblingsReady(children)) branchCandidates.add(parent);
        }

        boolean zoomParentReady(LodTile parent) {
            return parent.level > 0 && !blocked.contains(parent.key) && coverageMeshReady(parent)
                    && (drawTileKeys.contains(parent.key) || zoomPromotionParents.contains(parent.key));
        }

        boolean wantsZoomChildren(LodTile parent, double distance, int tier) {
            int span = tileSizeBlocks(parent.level);
            double dx = parent.tx * (double) span - x, dz = parent.tz * (double) span - z;
            if (skyline.matches(x, y, z) && skyline.hidden(dx + x, dz + z, span, 0, 320)) return false;
            double vertical=altitudeGap();
            double nextZoom=Math.min(zoomTarget,tier*2);
            double range=Math.hypot(distance,vertical);
            if(lens.valid()&&lens.retainedCellPixels(parent.level,range)*nextZoom<=1.75)return false;
            double quality=LodOverviewDetail.ringQuality(farQuality,vertical,distance,nextZoom);
            return range<quality*(1<<parent.level);
        }

        LodTile[] prepareZoomChildren(LodTile parent, long now, boolean local) {
            int span = tileSizeBlocks(parent.level);
            int childLevel = parent.level - 1, childSpan = span / 2;
            LodTile[] children = new LodTile[4];
            int required = 0;
            boolean missing = false;
            for (int i = 0; i < children.length; ++i) {
                int tx = parent.tx * 2 + (i & 1), tz = parent.tz * 2 + (i >> 1);
                if (distanceToTile(tx,tz,childSpan) > radius) continue;
                required |= 1 << i;
                LodTile child = store.get(childLevel, tx, tz);
                children[i] = child;
                missing |= child == null || !coverageMeshReady(child);
            }
            if (!local && missing) {
                if (incompleteZoomGroups >= MAX_PENDING_ZOOM_GROUPS) return null;
                ++incompleteZoomGroups;
            }
            for (int i = 0; i < children.length; ++i) {
                if ((required & (1 << i)) == 0) continue;
                LodTile child = children[i];
                if (child == null) child = children[i] = store.getOrCreate(childLevel, parent.tx * 2 + (i & 1), parent.tz * 2 + (i >> 1), now);
                if (child.known == 0) store.seedFromParent(child, now);
                keys.add(child.key);
                zoomGroupChildren.add(child.key);
                touch(child, now);
                if (!coverageMeshReady(child)) (local ? branchWork : zoomChildren).add(child);
            }
            zoomGroups.put(parent.key, children);
            zoomGroupParents.add(parent.key);
            return children;
        }

        boolean zoomSiblingsReady(LodTile[] children) {
            if (children == null) return false;
            for (LodTile child : children) if (child != null && !coverageMeshReady(child)) return false;
            return true;
        }

        void prepareLocalBranch(LodTile root, long now) {
            if (branchNodes.contains(root) || zoomGroupChildren.contains(root.key)) return;
            LodTile[] children = zoomGroups.get(root.key);
            for (int tier = zoomLimit * 2; tier < zoomTarget && zoomSiblingsReady(children); tier *= 2) {
                LodTile next = chooseBranchChild(children, tier);
                if (next == null) return;
                if (tier == zoomLimit * 2) {
                    branchNodes.add(root);
                    ++branchCount;
                }
                branchNodes.add(next);
                children = prepareZoomChildren(next, now, true);
                if (tier * 2 >= zoomTarget) branchFinalGroups.add(children);
            }
        }

        LodTile chooseBranchChild(LodTile[] children, int tier) {
            LodTile best = null;
            double closest = Double.POSITIVE_INFINITY;
            for (LodTile child : children) {
                if (child == null || !zoomParentReady(child)) continue;
                int span = tileSizeBlocks(child.level);
                double dx = child.tx * (double)span - x, dz = child.tz * (double)span - z;
                double focus = lens.focusDistance(dx, dz, span, y, (child.meshMinY + child.meshMaxY) * .5);
                boolean retained = publishedZoomBranchNodes.contains(child);
                if (!Double.isFinite(focus) || !retained && focus >= closest
                        || !wantsZoomChildren(child, distanceToTile(child.tx, child.tz, span), tier)) continue;
                if (retained) return child;
                best = child;
                closest = focus;
            }
            return best;
        }

        int countDrawnFinalBranches() {
            int count = 0;
            for (LodTile[] children : branchFinalGroups) {
                for (LodTile child : children) {
                    if (child == null || !drawKeys.contains(child.key)) continue;
                    int span = tileSizeBlocks(child.level);
                    if (!lens.visible(child.tx * (double)span - x, child.tz * (double)span - z, span, y)) continue;
                    if (drawnFinalBranchTile == null) drawnFinalBranchTile = child;
                    ++count;
                    break;
                }
            }
            return count;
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
            tierReadiness=null;
            skippedReadinessDemands=0;
        }
        void startDrawBuild(){
            previewRequests.clear();
            drawnZoomGroups.clear();
            if(aim!=null){
                aimSplits=new LodLongSet();
                aimReplaced=new LodLongSet();
                for(LodTile t:aim.work){
                    // Do not split for a pending child. Pin only complete, current
                    // meshes, then let the normal 4x4 fallback mask own every gap.
                    if(!coverageMeshReady(t) || t.meshedVersion!=t.meshInputVersion || !withinRings(t))continue;
                    t.drawBuildMeshStamp=coverageStamp;
                    for(int l=t.level+1;l<=top;++l){
                        int shift=l-t.level;
                        if(!aimSplits.add(tileKey(l,t.tx>>shift,t.tz>>shift)))break;
                    }
                }
            }
            boolean trackFog=Config.lodLoadingFog;
            drawBuild=new LodDrawSelection<>(x,z,radius,top,minTx,maxTx,minTz,maxTz,new LodDrawSelection.Access<>(){
                public LodTile get(int level,int tx,int tz){return store.tiles.get(tileKey(level,tx,tz));}
                public boolean split(int level,int tx,int tz){
                    long key=tileKey(level,tx,tz);
                    return (zoomGroupChildren.isEmpty() || !zoomGroupChildren.contains(key)) && splits.contains(key)
                            || !zoomGroupParents.isEmpty() && drawZoomGroup(key)
                            || aimSplits!=null&&aimSplits.contains(key)
                            || priorBranches!=null&&priorBranches.contains(key)&&wantsRingSplit(level,tx,tz);
                }
                public void replaced(LodTile tile){
                    // LodDrawSelection only calls this after all four quadrants
                    // are covered by current descendants. The history lookup
                    // alone is never proof of coverage or tier readiness.
                    if(aimReplaced!=null&&(aimSplits.contains(tile.key)
                            ||priorBranches!=null&&priorBranches.contains(tile.key)))aimReplaced.add(tile.key);
                }
                public boolean ready(LodTile tile){
                    if(aim!=null&&aim.keys.contains(tile.key)&&coverageMeshReady(tile)
                            &&tile.meshInputVersion==tile.meshedVersion)return true;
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
                public boolean clipWorld(){return clipWorld;}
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
                    if(stackSize>0){int at=--stackSize;visitOne(stack[at],previewAncestor[at],readyDepth[at],now);continue;}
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
                        if (prepareZoomGroups) orderZoomGroup(demand, now);
                        continue;
                    }
                    if(zoomCandidates!=null&&incompleteZoomGroups<MAX_PENDING_ZOOM_GROUPS){
                        if(preferredZoomOrder==null){
                            preferredZoomOrder=new ArrayList<>(zoomCandidates);
                            preferredZoomOrder.sort(ZOOM_BENEFIT.reversed());
                            zoomCandidates.clear();
                        }
                        if(preferredZoomCursor<preferredZoomOrder.size()){
                            prepareZoomGroup(preferredZoomOrder.get(preferredZoomCursor++).demand,now);
                            continue;
                        }
                    }
                    if (prepareLocalBranches && branchCount < MAX_LOCAL_ZOOM_BRANCHES) {
                        int retained = publishedZoomBranchNodes.size();
                        if (branchCursor < retained + branchCandidates.size()) {
                            LodTile root = branchCursor < retained ? publishedZoomBranchNodes.get(branchCursor)
                                    : branchCandidates.get(branchCursor - retained);
                            ++branchCursor;
                            prepareLocalBranch(root, now);
                            continue;
                        }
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
                        if(distanceToTile(keyX(key),keyZ(key),size)>radius)pruneSplits.remove();
                        continue;
                    }
                    if (VIEWPORT_ZOOM_ADVANCE && prepareZoomGroups && drawBuild.coverage >= radius) {
                        tierReadiness = new LodZoomTierReadiness();
                        cursor = 0;
                        phase = 12;
                    } else { phase=11;return; }
                }else if(phase==12){
                    if (cursor < demands.size()) {
                        TileDemand demand = demands.get(cursor++);
                        if (!Double.isFinite(demand.priority)) continue;
                        LodTile tile = demand.tile;
                        int span = tileSizeBlocks(tile.level);
                        double height = tile.height[136] > 0 ? tile.height[136] : 128;
                        int band = lens.horizontalBand(tile.tx * (double)span - x, tile.tz * (double)span - z,
                                span, y, height, LodZoomTierReadiness.BANDS);
                        boolean ready = tierReady(tile);
                        tierReadiness.add(band, ready, demand.distance < 256);
                        // Even if every remaining demand is ready, this snapshot
                        // can no longer pass. Keep its published tier and fallback.
                        if (!ready && !tierReadiness.canStillAdvance(demands.size())) {
                            skippedReadinessDemands = demands.size() - cursor;
                            phase=11;return;
                        }
                        continue;
                    }
                    phase=11;return;
                }else return;
            }
        }
    }

    private void stepSelectionBuild(long deadline,boolean mayCommit){
        SelectionBuild build=selectionBuild;if(build==null)return;
        if(zoomTimeline!=null)++build.timelineSlices;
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
        double oldGlobe = globeHorizon;
        LodView oldView=view;TerrainHorizon oldHorizon=horizon;LodLongSet oldSplits=splitTiles,oldRegions=activeRegions,oldBlocked=blockedRefinement,oldLoading=loadingMeshTiles;
        long oldRetainedStamp=retainedDetailStamp;retainedDetailStamp=build.retainedStamp;
        boolean oldFrontier=refinementFrontierPending;refinementFrontierPending=build.frontierPending;
        camX=build.x;camY=build.y;camZ=build.z;view=build.lens;horizon=build.skyline;splitTiles=build.splits;activeRegions=build.regions;blockedRefinement=build.blocked;
        globeHorizon = build.globe;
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
                boolean advanceZoom=build.stage==0&&build.moreZoomDetail&&build.zoomLimit==zoomDetailLimit&&!loadingCoverage
                        &&build.viewRevision==oldView.revision();
                LodZoomTierReadiness tierReadiness = build.tierReadiness;
                zoomReadinessSkippedDemands += build.skippedReadinessDemands;
                boolean earlyAdvance = advanceZoom && tierReadiness != null && !tierReadiness.complete()
                        && oldX == build.x && oldY == build.y && oldZ == build.z && tierReadiness.canAdvance();
                if (tierReadiness != null) advanceZoom &= tierReadiness.complete() || earlyAdvance;
                boolean globeReady = build.stage==0 && build.globe > 0 && !refinementFrontierPending;
                boolean layerReady=build.stage>0 && !refinementFrontierPending && build.drawBuild.coverage>=build.radius;
                for(TileDemand demand:build.demands){
                    LodTile tile=demand.tile;tile.selectionDistance=demand.distance;tile.workPriority=demand.priority;tile.focus=demand.focus;
                    if(layerReady&&!build.tierReady(tile))layerReady=false;
                    if (globeReady && Double.isFinite(demand.priority) && !build.covered(tile)
                            && (!coverageMeshReady(tile) || tile.gpuVertexCount > 0 && !build.drawKeys.contains(tile.key))) {
                        globeReady = false;
                    }
                    if(coverageComplete&&!build.radialCoverage&&Double.isFinite(demand.priority)){
                        anyVisible=true;
                        if(!build.covered(tile)&&(build.blocked.contains(tile.key)||!coverageMeshReady(tile)))coverageComplete=false;
                    }
                    if(advanceZoom&&tierReadiness==null&&Double.isFinite(demand.priority)&&!build.tierReady(tile))advanceZoom=false;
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
                awaitingJumpSelection = false;
                surfaceBase=new SurfaceBase(build.drawBuild.draws,build.drawKeys,build.drawBuild.fallbackMasks,build.top);
                publishSurface();
                zoomPromotionWork = build.zoomChildren;
                zoomPromotionParents = build.zoomGroupParents;
                zoomBranchWork = build.branchWork;
                publishedZoomBranchNodes = build.branchNodes;
                publishedFinalZoomBranches = build.countDrawnFinalBranches();
                if (firstLocalFinalGroupSeconds < 0 && publishedFinalZoomBranches > 0) {
                    firstLocalFinalGroupSeconds = (System.nanoTime() - createdNanos) / 1e9;
                    LodTile child = build.drawnFinalBranchTile;
                    firstLocalFinalTile = List.of(child.level, child.tx, child.tz);
                }
                promoteFinalZoomGroups = build.moreZoomDetail && build.zoomTarget <= build.zoomLimit*2;
                visibleZoomGroups = build.drawnZoomGroups.size();
                pendingZoomGroups = build.incompleteZoomGroups;
                if(zoomTimeline!=null&&build.zoomTarget>1.05){
                    int total=0,pending=0;
                    for(TileDemand demand:build.demands)if(Double.isFinite(demand.priority)){
                        ++total;
                        if(!build.tierReady(demand.tile))++pending;
                    }
                    zoomTimeline.commit(build.lens,camX,camY,camZ,build.drawKeys,build.zoomLimit,build.zoomTarget,
                            pending,total,pendingZoomGroups,visibleZoomGroups,meshInFlight.get(),
                            build.timelineStart,build.timelineSlices,advanceZoom);
                }
                if (firstFinalZoomGroupSeconds < 0
                        && (publishedFinalZoomBranches > 0 || promoteFinalZoomGroups && visibleZoomGroups > 0)) {
                    firstFinalZoomGroupSeconds = (System.nanoTime() - createdNanos) / 1e9;
                }
                build.previewRequests.addAll(zoomBranchWork);
                build.previewRequests.addAll(zoomPromotionWork);
                loadingPreviewWork=build.previewRequests;
                coverage=(float)build.drawBuild.coverage;
                visibleFogCoverage=(float)build.drawBuild.visibleCoverage;
                retainClientSamples(camX,camZ,build.radius);
                lastSelectMs=System.currentTimeMillis();lastSelectX=build.x;lastSelectY=build.y;lastSelectZ=build.z;
                selectedViewRevision=build.viewRevision;selectedTerrainRevision=build.nativeRevision;
                selectedGlobeHorizon = build.globe;
                selectedGlobeScale = build.lens.scale();
                selectedGlobeReady = globeReady;
                selectedGlobeDetailTier = build.globeTier;
                if (globeReady && build.globeTier > 1 && firstFineGlobeSeconds < 0) {
                    firstFineGlobeSeconds = (System.nanoTime() - createdNanos) / 1e9;
                }
                selectedOwnershipRevision=build.ownershipRevision;selectedHorizonPolicyRevision=build.policyRevision;selectedNativeCoverageRevision=build.coverageRevision;selectedDrawPromotionRevision=build.promotionRevision;
                selectedLoadingCoverage=build.coveragePass;
                selectedZoomDetailLimit=build.zoomLimit;
                selectedZoomDetailCapped=build.moreZoomDetail;
                selectedZoomed=build.lens.magnification()>1.05;
                if(layerReady && overviewLevel==build.stage){
                    overviewLevel=build.heldForOverview?build.stage-1:0;
                    selectionDirty=true;
                }
                if (advanceZoom) {
                    if (earlyAdvance) {
                        ++earlyZoomAdvances;
                        lastEarlyZoomFrom = build.zoomLimit;
                        lastEarlyZoomPending = tierReadiness.pending();
                        lastEarlyZoomTotal = tierReadiness.total();
                        lastEarlyZoomSeconds = (System.nanoTime() - createdNanos) / 1e9;
                    }
                    zoomDetailLimit*=2;
                }
                if(coverageComplete&&(build.radialCoverage?build.drawBuild.coverage>=build.radius:
                        anyVisible&&build.viewRevision==oldView.revision()))completeLoadingCoverage();
                ++selectionPasses;wakeMeshRequests();selectionBuild=null;committed=true;
            }
        }finally{
            build.frontierPending=refinementFrontierPending;
            camX=oldX;camY=oldY;camZ=oldZ;view=oldView;horizon=oldHorizon;
            globeHorizon = oldGlobe;
            retainedDetailStamp=oldRetainedStamp;
            if(!committed){refinementFrontierPending=oldFrontier;splitTiles=oldSplits;activeRegions=oldRegions;blockedRefinement=oldBlocked;loadingMeshTiles=oldLoading;selectionQuality=oldQ;selectionFarQuality=oldFar;nearOne=oldOne;nearTwo=oldTwo;nearFour=oldFour;}
            ++selectionSlices;maxSelectionMicros=Math.max(maxSelectionMicros,(System.nanoTime()-start)/1000d);
            LodWorkTrace.end(LodWorkTrace.Op.SELECT,start);
        }
    }

    private void completeLoadingCoverage(){
        loadingCoverage=false;selectionDirty=true;
        beginOverview();
        if(initialCoverageSeconds<0){
            initialCoverageSeconds=(System.nanoTime()-createdNanos)/1e9;
            String area=radialSeedCoverage()?"radial":"visible";
            System.out.println("[Neodymium LOD] Initial useful "+area+" coverage prepared in "+initialCoverageSeconds+" seconds; final refinement continues.");
        }
    }

    private void beginOverview(){
        overviewLevel=0;
        if(loadingCoverage||altitudeGap()<8192||!radialSeedCoverage())return;
        for(int level=MAX_LEVEL;level>1;--level)if(statLeavesPerLevel[level]>0){
            overviewLevel=level-1;
            break;
        }
    }

    // Keep the actual proof from the last global traversal. Never mutate
    // its list, key set or masks. The global traversal and local front can
    // finish in either order without losing a freshly published surface.
    private record SurfaceBase(List<LodTile> draws,LodLongSet keys,
                               IdentityHashMap<LodTile,Integer> masks,int top){}
    private SurfaceBase surfaceBase;
    private boolean surfaceDirty;
    private long surfaceAfter;
    private long surfacePublishes;

    /** Non-yielding render-owner commit: test current versions, transfer
     * only wholly covered footprints, and publish both lists atomically. */
    private void publishSurface(){
        SurfaceBase b=surfaceBase;
        surfacePatches=surfaceOwners=0;
        LodHorizonFocus.Plan demand=aimPlan;
        int prior=panSurfaces.size(),targets=demand==null?0:demand.work.size();
        if(!LodSurfaceSurvey.patches()||targets+prior==0||loadingCoverage
                ||awaitingJumpSelection||retainedCachePressure()){
            publishDrawSelection(b.draws,b.keys,b.masks,null);
            return;
        }
        long start=System.nanoTime();
        // Most frames after ordinary refinement need no transfer. In that
        // case keep the global proof by reference: no full-world copies.
        List<LodTile> next=b.draws;
        LodLongSet keys=b.keys;
        long now=System.currentTimeMillis();
        IdentityHashMap<LodTile,LodSurfaceCut> cuts=new IdentityHashMap<>();
        // Coarsest to finest means nested proposals can cut each other.
        // The nearest actual ancestor (not any ancestor) must own the entire
        // child. No inferred readiness/credit is given to the zoom ladder.
        int top=Math.max(panSurfaces.top(),demand==null?0:demand.maxLevel);
        for(int level=top;level>=0;level--){
            for(int i=0;i<targets+prior;i++){
                LodTile t;
                if(i<targets){
                    t=demand.work.get(i);
                }else{
                    long address=panSurfaces.key(i-targets);
                    if(keyLevel(address)!=level||keys.contains(address))continue;
                    // An old address is not a lease on a mesh. Require
                    // a complete live owner, unchanged source and edges,
                    // the current GPU origin and the same world store.
                    t=store.tiles.get(address);
                    if(t==null||t.meshedVersion!=t.meshInputVersion||t.dataVersion!=t.meshedSourceVersion
                            ||t.gpuAnchorX!=anchorX||t.gpuAnchorZ!=anchorZ)continue;
                }
                if(t.level!=level||keys.contains(t.key)||t.gpuVertexCount<=0||!withinRings(t,i<targets?0:panSurfaces.wheelZoom())
                        ||!coverageMeshReady(t)||t.meshInputVersion!=t.meshedVersion
                        &&!((i<targets||drawTileKeys.contains(t.key))&&t.canRetainPatch(anchorX,anchorZ)
                            ||drawTileKeys.contains(t.key)&&t.handoffSupport(anchorX,anchorZ,now))
                        ||t.covered||level>=3&&!t.waveEdges||!independentSurface(t))continue;
                int size=tileSizeBlocks(level);
                if(LodWorldBounds.needsClipping(t.tx*size,t.tz*size,size))continue;
                for(int gap=1;gap<=LodSurfaceCut.LEVELS&&level+gap<=b.top;gap++){
                    long key=tileKey(level+gap,t.tx>>gap,t.tz>>gap);
                    if(!keys.contains(key))continue;
                    LodTile owner=store.tiles.get(key);
                    if(owner!=null&&owner.cutFaces==null&&LodSurfaceCut.needsShelf(owner.level,owner.waveEdges)){
                        // An earlier loading mode may have populated this
                        // parent without side data. Keep drawing the uncut
                        // base until its normal replacement is available.
                        if(owner.meshInputVersion==owner.meshedVersion&&!owner.meshPending){
                            ++owner.meshInputVersion;
                            wakeMeshRequests();
                        }
                        break;
                    }
                    if(owner!=null&&coverageMeshReady(owner)&&LodSurfaceCut.transfer(owner,
                            b.masks.getOrDefault(owner,LodDrawSelection.FULL_DRAW_MASK),t,cuts)){
                        if(keys==b.keys){
                            keys=new LodLongSet(b.keys);
                            next=new ArrayList<>(b.draws.size()+targets+prior);
                            next.addAll(b.draws);
                        }
                        keys.add(t.key);
                        next.add(t);
                        touch(t,now);
                        ++surfacePatches;
                    }
                    break;
                }
            }
        }
        surfaceOwners=cuts.size();
        publishDrawSelection(next,keys,b.masks,cuts);
        ++surfacePublishes;surfaceAfter=start+16_000_000L;surfaceDirty=false;
        maxSurfaceMicros=Math.max(maxSurfaceMicros,(System.nanoTime()-start)/1e3);
        if(LodWorkTrace.ENABLED)LodWorkTrace.end(LodWorkTrace.Op.SURFACE,start);
    }
    private int surfacePatches,surfaceOwners;
    private double maxSurfaceMicros;

    // Leave native handoff and any native-backed interval entirely to
    // the ordinary traversal. Outside the 120-chunk shader mask no lookup
    // is needed. Within it, a closer hillside need not be delayed simply
    // because some other chunk in another direction has native geometry.
    private boolean independentSurface(LodTile t){
        double distance=tileDistance(t);
        if(distance>2816)return true;
        if(distance<=768||t.level>3)return false;
        int n=1<<t.level,x=t.tx<<t.level,z=t.tz<<t.level;
        for(int dz=0;dz<n;dz++)for(int dx=0;dx<n;dx++){
            long k=chunkKey(x+dx,z+dz);
            if(masked(x+dx,z+dz)||clientSamples.contains(k)
                    ||nativeDrawColumns.contains(k)||heldNativeColumns.contains(k)
                    ||nativeOwners.containsKey(k)||horizonProofs.containsKey(k))return false;
        }
        return true;
    }

    // Called only by the trajectory recorder on a witnessed loss of
    // a previously current raw owner. No extra work in ordinary gameplay.
    static void observeHandoff(StringBuilder out,LodTile t,long us,long revision,boolean restored){
        LodManager m=instance;
        if(m==null||out.length()>131072)return;
        SurfaceBase b=m.surfaceBase;
        int history=-1;
        for(int i=0;i<m.panSurfaces.size();i++)if(m.panSurfaces.key(i)==t.key){history=i;break;}
        out.append(us).append(',').append(revision).append(',').append(restored?1:0)
           .append(',').append(t.tx).append(',').append(t.tz)
           .append(',').append(m.aimed(t.key)?1:0).append(',').append(history)
           .append(',').append(m.panSurfaces.size()).append(',').append(m.aimPlan==null?0:m.aimPlan.work.size())
           .append(',').append(m.store.tiles.get(t.key)==t?1:0)
           .append(',').append(t.gpuAnchorX==m.anchorX&&t.gpuAnchorZ==m.anchorZ?1:0)
           .append(',').append(t.gpuVertexCount).append(',').append(m.independentSurface(t)?1:0)
           .append(',').append(t.dataVersion==t.meshedSourceVersion?1:0)
           .append(',').append(m.retainedCachePressure()?1:0).append(',').append(b==null?-1:b.top)
           .append(',').append(m.surfacePublishes).append(',');
        for(int l=1;l<=MAX_LEVEL;l++){
            long key=tileKey(l,t.tx>>l,t.tz>>l);
            LodTile owner=m.store.tiles.get(key);
            if(owner==null||!m.drawTileKeys.contains(key)&&!m.aimed(key))continue;
            out.append(l).append(':').append(m.drawTileKeys.contains(key)?'D':'-')
               .append(m.aimed(key)?'A':'-').append(b!=null&&b.keys.contains(key)?'B':'-')
               .append(coverageMeshReady(owner)?'R':'-').append(owner.drawCoversChunk(t.tx,t.tz)?'C':'-')
               .append(owner.cutFaces!=null?'S':'-').append(owner.waveEdges?'W':'-')
               .append(owner.meshedVersion==owner.meshInputVersion?'F':'-').append('/');
        }
        out.append('\n');
    }

    private void publishIfDue(long grace){
        if(surfaceDirty&&surfaceBase!=null&&LodSurfaceSurvey.waves()&&(aimPlan!=null||panSurfaces.size()>0)
                &&!loadingCoverage&&!awaitingJumpSelection&&frameWorkNanos<workLimit(3_000_000L)
                &&System.nanoTime()-surfaceAfter>=grace&&!retainedCachePressure()){
            long begin=System.nanoTime();
            publishSurface();
            frameWorkNanos+=System.nanoTime()-begin;
        }
    }

    private void publishDrawSelection(List<LodTile> next,LodLongSet keys,IdentityHashMap<LodTile,Integer> masks,
                                      IdentityHashMap<LodTile,LodSurfaceCut> cuts){
        boolean listChanged=next.size()!=drawTiles.size();
        boolean maskChanged=false;
        for(int i=0;i<next.size();++i){
            LodTile tile=next.get(i);
            // Offscreen coverage must remain eligible after a temporary coarsening.
            tile.wasPublished=true;
            if(!listChanged&&tile!=drawTiles.get(i))listChanged=true;
            int mask=masks.getOrDefault(tile,LodDrawSelection.FULL_DRAW_MASK);
            LodSurfaceCut cut=cuts==null?null:cuts.get(tile);
            if(tile.drawCoverageMask!=mask||!LodSurfaceCut.same(tile.surfaceCut,cut)){
                tile.surfaceCut=cut;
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
        int low=(int)Math.floor(Math.min(proof.low,horizon.minEyeY()));
        int top=(int)Math.ceil(Math.max(high,horizon.maxEyeY()));
        // A solid box may be buried in a larger hill. Its entering face can
        // occur before the box's neighboring columns, anywhere along this ray.
        // Bound every eye-to-volume segment, plus boundary-face neighbors.
        int minCx=Math.min(cx,(int)Math.floor(horizon.minEyeX()/16))-1;
        int maxCx=Math.max(cx,(int)Math.floor(horizon.maxEyeX()/16))+1;
        int minCz=Math.min(cz,(int)Math.floor(horizon.minEyeZ()/16))-1;
        int maxCz=Math.max(cz,(int)Math.floor(horizon.maxEyeZ()/16))+1;
        return nativeView.claritas$occlusionVolumeReady(minCx,maxCx,minCz,maxCz,low,top);
    }

    private boolean canCullHorizon(double eyeX,double eyeY,double eyeZ,LodHooks.RenderView nativeView){
        if (!(realFar>=horizonRealFar && horizon.matches(eyeX,eyeY,eyeZ))) return false;
        return PARTIAL_HORIZON_PROOFS?readyDrawHorizonSources(nativeView):nativeProofsReady(horizonColumns,nativeView);
    }

    private boolean readyDrawHorizonSources(LodHooks.RenderView nativeView) {
        horizonReadySources.clear();
        boolean rejected=false;
        nativeView.claritas$beginOcclusionBatch();
        try {
            for (int source=horizonUsedSources.nextSetBit(1);source>=0;source=horizonUsedSources.nextSetBit(source+1)) {
                HorizonDrawSource input=horizonDrawSources.get(source-1);
                int cx=chunkKeyX(input.key),cz=chunkKeyZ(input.key);
                HorizonProof proof=horizonProofs.get(input.key);
                boolean ready=proof!=null && proof.identity==input.proofIdentity && masked(cx,cz)
                        && nativeProofReady(cx,cz,proof,nativeView);
                if (ready) horizonReadySources.set(source);
                else rejected=true;
            }
        } finally {
            nativeView.claritas$endOcclusionBatch();
        }
        // Joined proofs can span multiple source columns. They still require all
        // sources to pass, while single-column bins can be used independently.
        horizon.updateDrawSources(horizonReadySources,TerrainHorizon.JOIN_OCCLUDERS && !rejected);
        boolean usable=!horizonReadySources.isEmpty();
        if (usable && rejected) ++horizonDrawPartialFrames;
        return usable;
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
                &&t.wasPublished);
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
        double d = LodWorldBounds.distance(camX, camZ, (double) tx * size, (double) tz * size, size);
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
        double d = LodWorldBounds.distance(camX, camZ, (double) tx * size, (double) tz * size, size);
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
        return shouldSplit(level,tx,tz,distance,coveragePass,zoomRefinement,1);
    }
    private boolean shouldSplit(int level,int tx,int tz,double distance,boolean coveragePass,double zoomRefinement,int readyDepth) {
        if(level==0)return false;
        int size=tileSizeBlocks(level);
        double vertical=altitudeGap();
        double range=Math.hypot(distance,vertical);
        long key=tileKey(level,tx,tz);
        boolean flatDetail=flatProfile!=null && flatDetailTiles.contains(key);
        if(flatProfile!=null){
            // A uniform tile is already exact. Its texture and native mask
            // are evaluated in world space, regardless of the tile size.
            if(!flatDetail){splitTiles.remove(key);return false;}
            // Spend detail on real features, where the ordinary median can
            // average an entire roof into the plain. Publish the split to
            // the draw traversal so it can reach the prepared descendants.
            if(level>FlatLodProfile.MAX_DETAIL_LEVEL){splitTiles.add(key);return true;}
        }
        boolean near=range<nearOne || level>1&&range<nearTwo || level>2&&range<nearFour;
        if(coveragePass&&radialSeedCoverage()){
            boolean split=range<128||view.retainedCellPixels(level,range)>COVERAGE_TARGET_CELL_PIXELS;
            blockedRefinement.remove(key);
            LodTile parent=store.tiles.get(key);
            if(parent!=null){
                parent.retainedDetailStamp=retainedDetailStamp;
                parent.retainedDetailAllowed=retainParent(parent,range);
                parent.loadingDetailAllowed=false;
            }
            if(split)splitTiles.add(key);else splitTiles.remove(key);
            return split;
        }
        // Visibility can order jobs and cull draws, but cannot move a detail boundary.
        if(horizon.matches(camX,camY,camZ)&&horizon.hidden(tx*(double)size,tz*(double)size,size,0,320)){
            splitTiles.remove(key);return false;
        }
        boolean alreadySplit=splitTiles.contains(key);
        double zoom=coveragePass?1:view.magnification()/zoomRefinement;
        boolean inZoomLens=!coveragePass&&zoom>1.05&&globeHorizon==0
                &&view.visible(tx*(double)size-camX,tz*(double)size-camZ,size,camY);
        double activeZoom=inZoomLens?zoom:1;
        double detail=flatDetail?selectionQuality*2*activeZoom:ringQuality(distance,vertical,activeZoom);
        boolean split=near || range<detail*(1<<level);
        if(split&&!near&&inZoomLens&&!flatDetail&&view.valid()
                &&view.retainedCellPixels(level,range)*activeZoom<=1.75){
            // Stop splitting subpixel zoomed cells without ever coarsening below the 1x ring.
            split=range<ringQuality(distance,vertical,1)*(1<<level);
        }
        LodTile parent=store.tiles.get(key);
        if(parent!=null){
            parent.retainedDetailStamp=retainedDetailStamp;
            parent.retainedDetailAllowed=retainParent(parent,range);
            parent.loadingDetailAllowed=range>=nearFour && view.retainedCellPixels(level,range)*activeZoom<=COVERAGE_TARGET_CELL_PIXELS;
        }
        blockedRefinement.remove(key);
        if(split&&SLICED_SELECTION&&flatProfile==null&&!coveragePass&&(range>192||size>256)){
            // Establish exact parent data before expanding children. A parent
            // too coarse to show must not delay the initial useful-size visible
            // tiles. That pass already bounds screen-space error; its leaves
            // can be generated directly, without successive discarded ancestors.
            // A staged zoom with a published radial footprint can also fill
            // its bounded tier directly. The unchanged position still has the
            // previous draw list available as fallback until this tier is ready.
            boolean retainedZoomCoverage=zoomRefinement>1&&inZoomLens&&radialSeedCoverage()
                    &&camX==lastSelectX&&camY==lastSelectY&&camZ==lastSelectZ&&coverage>=LodSettings.radius();
            // A 4x4 fallback mask covers at most grandchildren (depth 2 below a ready ancestor).
            // Never split past depth 2 without a ready bridge mesh, or LodDrawSelection rolls
            // back the visible great-grandchild whenever an offscreen sibling is unready.
            if(inZoomLens&&readyDepth>=2&&(parent==null||!coverageMeshReady(parent))){
                refinementFrontierPending=true;split=false;blockedRefinement.add(key);loadingMeshTiles.add(key);
            }else if(!alreadySplit&&!retainedZoomCoverage&&(parent==null||!parent.isCompleteFor())){
                refinementFrontierPending=true;split=false;blockedRefinement.add(key);
            }
        }
        if(split)splitTiles.add(key);else splitTiles.remove(key);
        return split;
    }

    private double ringQuality(double distance,double vertical,double zoom){
        // Stable curved globes stage an intermediate tier before the full preset.
        if(globeHorizon>0 && distance>globeHorizon)return LOADING_COVERAGE_QUALITY;
        double q=LodOverviewDetail.ringQuality(selectionFarQuality,vertical,distance,zoom);
        return globeHorizon>0 && globeDetailTier==1?q*.5:q;
    }

    private double activeRingZoom(){
        double target=terrainZoomTarget(view);
        double requested=LodZoom.requested();
        if(requested>1.05){
            target=Math.max(target,LodZoomViewTiers.target(requested,HALF_TERRAIN_ZOOM));
        }
        return target;
    }

    // Predictors can prepare terrain early, but cannot promote it beyond the
    // final optical ring. A child is eligible only if its parent would split.
    private boolean wantsRingSplit(int level,int tx,int tz){
        return wantsRingSplit(level,tx,tz,0);
    }

    private boolean wantsRingSplit(int level,int tx,int tz,double heldZoom){
        int span=tileSizeBlocks(level);
        double distance=LodWorldBounds.distance(camX,camZ,tx*(double)span,tz*(double)span,span);
        double vertical=altitudeGap(),range=Math.hypot(distance,vertical);
        if(range<nearOne || level>1&&range<nearTwo || level>2&&range<nearFour)return true;
        if(range<ringQuality(distance,vertical,1)*(1<<level))return true;
        double target=Math.max(activeRingZoom(),LodZoomViewTiers.target(heldZoom,HALF_TERRAIN_ZOOM));
        if(target<=1.05 || globeHorizon>0)return false;
        if(!view.visible(tx*(double)span-camX,tz*(double)span-camZ,span,camY))return false;
        return range<ringQuality(distance,vertical,target)*(1<<level)
                && (!view.valid() || view.retainedCellPixels(level,range)*target>1.75);
    }

    private boolean withinRings(LodTile tile){
        return withinRings(tile,0);
    }

    private boolean withinRings(LodTile tile,double heldZoom){
        return tile.level==MAX_LEVEL || wantsRingSplit(tile.level+1,tile.tx>>1,tile.tz>>1,heldZoom);
    }

    private boolean retainParent(LodTile tile,double range) {
        double pixels=view.retainedCellPixels(tile.level,range);
        // The near corner of a partially drawn tile can cross the ordinary limit
        // before its remaining drawn quadrants. Give existing coverage room to
        // resolve its children during approach.
        return pixels<=RETAINED_CELL_PIXELS || pixels<=RETAINED_PARTIAL_CELL_PIXELS
                && !tile.fullDraw() && drawTileKeys.contains(tile.key);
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
        horizon.reset(camX,camY,camZ,horizonStepX,horizonStepZ);
        horizonColumns.clear();
        if (PARTIAL_HORIZON_PROOFS) {
            horizonDrawSources.clear();
            horizonUsedSources.clear();
        }
        horizonNeedsRetry=false;
        horizonBlockedNativeColumns=0;
        if(camY>=320 || WorldCurvature.radiusAtEye(camY)>0 || Boolean.getBoolean("neodymium.lod.disableHorizon"))return;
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
                int[] tops=LodSolidPatches.prove(tile.groundArray(),tile.height,low,(x,y,z)->{
                    int id=chunk.getBlockID(x,y,z);
                    return id>0&&Block.blocksList[id]!=null&&Block.blocksList[id].isOpaqueCube();
                });
                proof=new HorizonProof(chunk,revision,tile.dataVersion,low,tops);horizonProofs.put(key,proof);
            }
            int high=proof.maxTop();if(high<=proof.low)continue;
            if(!nativeProofReady(cx,cz,proof,nativeView)){
                ++horizonBlockedNativeColumns;horizonNeedsRetry=true;continue;
            }
            int source=PARTIAL_HORIZON_PROOFS?horizonDrawSources.size()+1:0;
            for(int patch=0;patch<LodSolidPatches.COUNT;++patch){
                int patchHigh=proof.tops[patch];if(patchHigh<=proof.low)continue;
                int size=LodSolidPatches.SIZE;
                double x0=cx*16d+(patch%LodSolidPatches.ACROSS)*size,z0=cz*16d+(patch/LodSolidPatches.ACROSS)*size;
                // Native geometry outside its own clipping plane cannot serve
                // as an occluder for the much farther LOD projection. A sphere
                // inside the native far plane is conservative for every view.
                if(horizon.withinNativeFar(x0,z0,size,proof.low,patchHigh,realFar)){
                    horizon.add(x0,z0,size,proof.low,patchHigh,source);
                    horizonColumns.add(key);
                }
            }
            if (PARTIAL_HORIZON_PROOFS && horizonColumns.contains(key)) horizonDrawSources.add(new HorizonDrawSource(key,proof.identity));
        }
        }finally{nativeView.claritas$endOcclusionBatch();}
        if (PARTIAL_HORIZON_PROOFS) {
            if (TerrainHorizon.JOIN_OCCLUDERS) horizonUsedSources.set(1,horizonDrawSources.size()+1);
            else horizon.drawSources(horizonUsedSources);
        }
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
        boolean aimActive=hasActiveAim();
        if(awaitingJumpSelection || now-lastRefillMs<(aimActive?2:8))return;
        if(mainQueue.size()>(aimActive?1024:512)){
            if(extraAimWork)++aimQueueDeferrals;
            return;
        }
        lastRefillMs=now;
        long start=LodWorkTrace.begin();
        try{refillData(now);}finally{LodWorkTrace.end(LodWorkTrace.Op.REQUESTS,start);}
    }

    private void refillData(long now) {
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
        // The cold strip can expand from ~10 to ~400 source cells in
        // two slices. Bound the *next* input packet when the render
        // owner already has a full packet, not the supply of outputs.
        // Preserve both the far and ordinary reserves within that packet.
        if(aimPlan!=null&&aimWaves.feedingBelt(System.nanoTime()))
            budget[0]=Math.min(budget[0],mainQueue.size()>512?96:256);
        boolean genFull = LodGenerator.queued.get() >= generationQueueLimit();
        if((selectedLoadingCoverage||overviewLevel>0&&!selectedZoomed)&&radialSeedCoverage()){
            // Finish the closest tiles before distributing samples across later
            // rings. A complete sample grid can mesh immediately.
            for(LodTile tile:leaves){
                if(budget[0]<=0||genFull||overviewLevel>0&&LodGenerator.sparseOutstanding.get()>=48)break;
                requestTileData(tile,4,now,budget,false,true,false,0);
            }
            return;
        }
        // A full ordinary queue can be waiting for a server tick while
        // validated sparse workers are free. Fill only already-free slots
        // from proven index misses. Do not enqueue a fallback on this path.
        if(genFull && aimPlan!=null && savedRegions!=null && DIRECT_INDEXED_SEEDS
                && (extraAimWork || aimBudget.spareRefill(mainQueue.size()))
                && radialSeedCoverage() && LodGenerator.checkedSparsePending()==0){
            int free=LodGenerator.sparseLimit(this)-LodGenerator.sparseOutstanding.get();
            if(free>=32){
                int probes=extraAimWork?128:64;
                long before=indexedSeedDispatches;
                requestAim(now,new int[]{Math.min(free,probes),4,probes},true);
                if(!extraAimWork)aimSpareDispatches+=indexedSeedDispatches-before;
            }
        }
        if(!genFull){
            if(aimPlan!=null){
                requestAim(now,budget,false);
                // While aimed horizon tiles still need generation, do not let thousands
                // of background leaves flood the GPU/worker/mainQueue pipeline.
                if(aimWorkUntil!=0 && (LodGenerator.sparseOutstanding.get()>=48 || mainQueue.size()>=64))return;
            }
            requestVisibleZoomData(now,budget);
            if(budget[0]<=0)return;
        }
        // While zoomed in and refining, spend 100% of generation/mesh/VRAM bandwidth
        // on the zoomed viewport instead of filling 360-degree offscreen rings behind us.
        if(selectedZoomed && (zoomRefinementPending() || hasActiveAim() && aimWorkUntil!=0)
                && coverage>=LodSettings.radius())return;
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
            if(coarsest>=0) {
                int remaining=budget[0]-Math.max(1,budget[0]/4);
                if (FINISH_COARSE_REFINEMENT && initialCoverageSeconds>=0)
                    finishCoarseTiles(now,budget,remaining,coarsest);
                else requestDataPasses(now,budget,false,false,false,remaining,coarsest);
            }
        }
        if(LodZoom.magnification()>1.05)requestDataPasses(now,budget,genFull,false,true,Math.max(1,budget[0]/4),-1);
        requestDataPasses(now,budget,genFull,false,false,0,-1);
    }

    private void finishCoarseTiles(long now,int[] budget,int reserve,int level) {
        // Coverage already has a drawable parent. Complete a visible grid so it
        // can replace that parent before spending this share on the next tile.
        // Keep each grid's existing I/O priorities as well as the refill limit.
        for (LodTile tile : workLeaves) {
            if (budget[0]<=reserve || !Double.isFinite(tile.workPriority)) return;
            if (tile.level!=level || tile.covered || tile.isCompleteFor()) continue;
            for (int pass=0;pass<=4 && budget[0]>reserve;++pass)
                requestTileData(tile,pass,now,budget,false,false,false,reserve);
        }
    }

    private void requestVisibleZoomData(long now,int[] budget){
        if(!selectedZoomed||!radialSeedCoverage())return;
        int initial=budget[0];
        // Leave a distinct reserve for the viewport-wide tier and its turn margin.
        if (!zoomBranchWork.isEmpty() && budget[0] >= 4) {
            int reserve = budget[0] - Math.max(1, budget[0] / 16);
            for (LodTile tile : zoomBranchWork) {
                if (budget[0] <= reserve) break;
                requestTileData(tile, 4, now, budget, false, false, true, reserve);
            }
        }
        if(zoomTimeline!=null)zoomTimeline.branches+=initial-budget[0];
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
            if(zoomTimeline!=null)zoomTimeline.groups+=before-budget[0];
        }
        // Finish visible tiles in projected priority order, including at the
        // final tier. Published radial terrain remains the fallback. Offscreen
        // requests can use the slots left while visible data is in flight.
        int before=budget[0];
        for(LodTile tile:workLeaves){
            if(budget[0]<=0||!Double.isFinite(tile.workPriority))break;
            int available=budget[0];
            requestTileData(tile,4,now,budget,false,false,true,0);
            if(zoomTimeline!=null)zoomTimeline.visible(available-budget[0],selectedZoomDetailCapped,tile.selectionDistance);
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
                requestTileData(t,pass,now,budget,false,near,focus,reserve);
            }
            if(!near&&!focus&&levelFilter<0)progressivePass=Math.min(4,pass+1);
        }
    }

    private void requestTileData(LodTile t,int pass,long now,int[] budget,boolean immediateOnly,boolean near,boolean focus,int reserve){
        if(t.covered||t.isCompleteFor())return;
        LodStore.Region r=store.regions.get(regionKeyOf(t.level,t.tx,t.tz));
        if(LodAimTrace.active!=null&&focus)LodAimTrace.active.eligible(t,r!=null&&r.state==LodStore.REGION_LOADED);
        if(r==null||r.state!=LodStore.REGION_LOADED)return;
        boolean aimBurst=hasActiveAim()&&(extraAimWork||aimWaves.feedingBelt(System.nanoTime())
                ||aimWaves.pressingCold()&&System.nanoTime()<aimWorkUntil-4_500_000_000L);
        boolean priorityBatch=loadingCoverage||overviewLevel>0&&!selectedZoomed||LodLoading.turbo()||focus&&aimed(t.key);
        boolean allowBatch=priorityBatch||(focus&&selectedZoomed&&!aimBurst||!hasActiveAim()||aimWorkUntil==0)
                &&LodGenerator.sparseOutstanding.get()<48&&mainQueue.size()<64;
        if(allowBatch&&t.level>=3&&pass>=4){
            int batchStatus=tryRequestTileBatch(t,now);
            if(batchStatus!=0){
                if(batchStatus==2){
                    int cost=priorityBatch?2:16;
                    budget[0]=Math.max(reserve,budget[0]-cost);
                    if(immediateOnly)budget[2]=Math.max(0,budget[2]-cost);
                }
                return;
            }
        }
        int level=t.level,grid=level<=4?1<<level:CELLS;
        int lastPass=Integer.numberOfTrailingZeros(grid);
        if(pass>lastPass&&pass<4)return;
        int effectivePass=Math.min(pass,lastPass),stride=grid>>effectivePass;
        for(int b=0;b<grid;b+=stride)for(int a=0;a<grid;a+=stride){
            if(budget[0]<=reserve||immediateOnly&&budget[2]<=0)return;
            if(effectivePass>0&&effectivePass<lastPass&&a%(stride*2)==0&&b%(stride*2)==0)continue;
            int cx,cz;
            if(level<=4){
                int n=16>>level;
                if(!cellsInexact(t,a*n,b*n,n))continue;
                cx=(t.tx<<level)+a;cz=(t.tz<<level)+b;
            }else{
                if((t.flags[b*CELLS+a]&LodTile.CENTER)!=0)continue;
                cx=sampleChunk(t,t.tx,a);cz=sampleChunk(t,t.tz,b);
            }
            int before=budget[0];
            long priority=(near?0:focus?1_000_000L:5_000_000L)+pass*1_000_000L+(long)Math.min(999_999,t.workPriority);
            request(cx,cz,extraAimWork&&focus&&aimed(t.key)?1000:priority,budget,immediateOnly);
            if(before!=budget[0]){if(near)++nearPriorityRequests;else ++backgroundRequests;}
            if(zoomTimeline!=null)zoomTimeline.requests+=before-budget[0];
        }
    }

    private void request(int cx, int cz, long priority, int[] budget, boolean immediateOnly) {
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
        if(budget[0]<=0)return;
        if(immediateOnly){
            // Client thread only. Worker callbacks are applied later through
            // mainQueue, with the original epoch and visit rechecks intact.
            --budget[2];
            if(!LodWorldBounds.insideChunk(cx,cz)||!savedRegions.indexedUnvisitedMiss(cx,cz)
                    ||!LodGenerator.tryIndexedSeed(key,epoch))return;
            requested.put(key,System.currentTimeMillis());
            if(LodAimTrace.active!=null)LodAimTrace.active.issued(aimPlan,cx,cz,key);
            ++indexedSeedDispatches;
            --budget[0];
            return;
        }
        if(LodAimTrace.active!=null)LodAimTrace.active.issued(aimPlan,cx,cz,key);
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
        if (awaitingJumpSelection) return;
        long start=System.nanoTime();
        try{requestMeshesImpl(now);}finally{maxMeshRequestMicros=Math.max(maxMeshRequestMicros,(System.nanoTime()-start)/1000d);}
    }
    private void requestMeshesImpl(long now) {
        if (!gpuReady || !meshInputsNeedWork&&now<nextMeshWorkMs)
            return;
        meshInputsNeedWork=true;
        if(meshScanLeaves!=workLeaves||meshScanPreviews!=loadingPreviewWork){meshScanLeaves=workLeaves;meshScanPreviews=loadingPreviewWork;meshScanCursor=0;}
        if(meshScanCursor==0){meshScanRevision=meshWakeRevision;meshScanRetryAt=Long.MAX_VALUE;}
        long deadline=System.nanoTime()+(selectionBuild!=null?600_000L:1_000_000L);int scheduled=0,checked=0;
        LodHorizonFocus.Plan aim=aimPlan;
        int targets=aim==null?0:aim.work.size(),focus=0;
        // New aim inputs can finish while the ordinary cursor is thousands
        // of tiles away. Revisit this bounded prefix without resetting the
        // background scan or spending its fourth submission.
        int ordinary=workLeaves.size()+loadingPreviewWork.size();
        // The first-contact lane bypasses sibling and support queueing,
        // not validity tests. A blocked contact never costs a submission.
        // Keep the old crest list for non-wave plans. Never spend the
        // ordinary fourth slot or extend the existing frame deadline.
        List<LodTile> first=aim==null?List.of():aim.contacts.isEmpty()?aim.front:aim.contacts;
        int front=first.size(),visits=front+targets*2,contactsBuilt=0;
        // The source/front can complete hundreds of adjacent one-block
        // jobs together. Use spare capacity without expanding the existing
        // one-millisecond CPU deadline or consuming the ordinary slot.
        int limit=aim!=null&&LodSurfaceSurvey.waves()?(extraAimWork?32:20)
                :(selectedZoomed&&!loadingCoverage&&zoomRefinementPending()?12:4);
        // Fresh raw columns can invalidate their wider L3 support before
        // the render owner sees even its first version. Rebuild a missing
        // support in parallel with the raw wave; do not force the viewer
        // back to a 64-block plateau behind the entire guard queue.
        int repair=0,repairs=0;
        int scan=aim!=null&&LodSurfaceSurvey.waves()&&aimWorkUntil!=0?Math.min(targets,896):0;
        while(meshScanCursor<ordinary || focus<visits) {
            // Empty/ineligible prefixes used to ignore the deadline entirely.
            // Preserve the cursor across frames instead of rescanning them.
            if(scheduled>=limit||((checked++&63)==0||scheduled>0)&&System.nanoTime()>=deadline)return;
            if (meshInFlight.get() >= MAX_MESH_OUTSTANDING)
                return;
            boolean priority=focus<visits && (scheduled<limit-1 || meshScanCursor>=ordinary);
            boolean support=priority&&repair<scan;
            boolean foreground=priority&&!support&&focus<front;
            boolean refreshing=focus>=front+targets;
            LodTile t=!priority?meshWorkTile(meshScanCursor++):support?aim.work.get(repair++)
                    :foreground?first.get(focus++):aim.work.get(focus++-front-(refreshing?targets:0));
            if(support){
                if(t.level!=3||!coverageMeshReady(t)||surfaceBase!=null&&surfaceBase.keys.contains(t.key)
                        ||drawTileKeys.contains(t.key)&&t.canRetainPatch(anchorX,anchorZ))continue;
            }else if(priority&&!foreground){
                boolean needsFirst=!coverageMeshReady(t)||t.level>=3&&LodSurfaceSurvey.patches()&&!t.waveEdges;
                if(refreshing==needsFirst)continue;
            }
            boolean seal=aim!=null&&LodSurfaceSurvey.patches()&&t.level>=3&&(priority||aimed(t.key));
            if(!submitMesh(t,now,priority,foreground,support,seal))continue;
            ++scheduled;
            if(support&&++repairs>=(extraAimWork?2:1))repair=scan;
            if(foreground&&++contactsBuilt>=(aim.contacts.isEmpty()?2:extraAimWork?16:8))focus=front;
        }
        meshScanCursor=0;meshInputsNeedWork=meshWakeRevision!=meshScanRevision;nextMeshWorkMs=meshScanRetryAt;
    }

    // Service first contributions as a separate stage *before* ordinary
    // tree work can use the frame. Input comes from the current store,
    // after batched neighbor invalidation, never from a worker snapshot.
    // In a dense cold strip a new adjacent chunk can invalidate that
    // first result before the atomic swap. Re-close those joins in the
    // same bounded lane without claiming or showing the stale mesh.
    private void streamFirstMeshes(boolean ridge){
        if((!ridge&&!contactStream.pending())||aimPlan==null||awaitingJumpSelection||loadingCoverage
                ||!gpuReady||LodLoading.turbo()||retainedCachePressure())return;
        long remaining=workLimit(ridge?3_650_000L:2_000_000L)-frameWorkNanos;
        int high=ridge?MAX_MESH_OUTSTANDING*2/3:MAX_MESH_OUTSTANDING/2;
        if(remaining<100_000L||meshInFlight.get()>=high)return;
        long start=System.nanoTime();
        if(start<nextGpuUploadRetryNanos)return;
        long deadline=start+Math.min(remaining,ridge?790_000L:extraAimWork?750_000L:550_000L);
        int limit=ridge?22:extraAimWork?20:14;
        long now=System.currentTimeMillis();
        for(int n=0;n<96&&limit>0&&System.nanoTime()<deadline;n++){
            if(meshInFlight.get()>=high)break;
            LodTile t=contactStream.poll();
            if(t==null){
                if(!ridge)break;
                t=contactStream.join(96);
                if(t==null)break;
            }else if(t.hasMesh())continue;
            if(t.meshPending||store.tiles.get(t.key)!=t)continue;
            if(submitMesh(t,now,true,true,false,false)){
                ++contactSubmissions;
                --limit;
            }
        }
        long cost=System.nanoTime()-start;
        frameWorkNanos+=cost;
        maxContactBurstMicros=Math.max(maxContactBurstMicros,cost/1000d);
    }

    private boolean submitMesh(LodTile t,long now,boolean priority,boolean foreground,boolean support,boolean seal){
        if (t.covered || t.meshPending || t.meshInputVersion == t.meshedVersion&&(!seal||t.waveEdges) || !t.isCompleteFor()
                || blockedRefinement.contains(t.key)&&!aimed(t.key)&&!loadingMeshTiles.contains(t.key))
            return false;
        boolean recovering=false;
        if(uploadRetries!=null){
            long after=retryUploadAfter(t);
            if(after>now){meshScanRetryAt=Math.min(meshScanRetryAt,after);return false;}
            recovering=after!=0;
        }
        // Neighbor samples can invalidate an otherwise complete first
        // mesh. Coalesce those updates, but not for almost a whole zoom.
        boolean joining=foreground&&priority&&t.level==0&&t.hasMesh()
                &&t.dataVersion==t.meshedSourceVersion&&aimWaves.feedingBelt(System.nanoTime());
        boolean sealedCoarseReady=t.level>=3&&t.waveEdges&&coverageMeshReady(t)
                &&t.gpuAnchorX==anchorX&&t.gpuAnchorZ==anchorZ;
        long cooldown;
        if(sealedCoarseReady){
            cooldown=t.dataVersion==t.meshedSourceVersion?MESH_REBUILD_MIN_MS:(support&&aimWorkUntil!=0?64L:350L);
        }else{
            cooldown=joining?24L:support?32L:priority&&(foreground||!t.wasPublished||extraAimWork)?64L:MESH_REBUILD_MIN_MS;
        }
        if (now - t.lastMeshBuildMs < cooldown){
            meshScanRetryAt=Math.min(meshScanRetryAt,t.lastMeshBuildMs+cooldown);
            return false;
        }
        LodStore.Region r = store.regions.get(regionKeyOf(t.level, t.tx, t.tz));
        if (r == null || r.state != LodStore.REGION_LOADED)
            return false;
        t.meshPending = true;
        if(LodAimTrace.active!=null)LodAimTrace.active.schedule(t);
        t.lastMeshBuildMs = now;
        long inputStart=LodWorkTrace.begin();
        LodMesher.Heights heights=LodMesher.captureHeights(store,t);
        float[][] edges=heights.edges;
        if(flatProfile!=null){
            float surface=flatProfile.surfaceHeight();
            for(float[] edge:edges)
                for(int i=0;i<edge.length;++i)
                    if(edge[i]<0)edge[i]=surface;
        }
        LodMesher.Input in = new LodMesher.Input(store,t,heights,anchorX,anchorZ,gpu.indexed(),
                flatProfile!=null,gpu.packedMaterials(),seal,Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY);
        if(aimed(t.key))store.rememberRim(t,in);
        LodWorkTrace.end(LodWorkTrace.Op.MESH_INPUT,inputStart);
        meshInFlight.incrementAndGet();
        try {
            LodAimTrace a=LodAimTrace.active;
            LodAimTrace.Row row=a==null?null:a.row(t);
            boolean retry=recovering;
            Runnable build=()->buildForUpload(in,t,retry,a,row);
            meshExec.execute(new PTask(meshWorkPriority(t),seq.incrementAndGet(),build));
        } catch (RejectedExecutionException failure) {
            meshInFlight.decrementAndGet();
            t.meshPending=false;
            if(!priority)--meshScanCursor;
            throw failure;
        }
        return true;
    }

    private void buildForUpload(LodMesher.Input in,LodTile t,boolean recovering,LodAimTrace a,LodAimTrace.Row row){
        try{
            boolean first=row!=null&&row.buildStart==0;
            if(first)row.buildStart=a.time();
            LodMesher.Result result=meshers.get().build(in,recovering?t:null);
            if(first)row.buildEnd=a.time();
            meshResults.add(result);
        }
        catch(Throwable failure){
            failure.printStackTrace();
            mainQueue.add(()->{++statMeshFailures;LodTile failed=store.tiles.get(in.key);if(failed==t){failed.meshPending=false;wakeMeshRequests();}});
            meshInFlight.decrementAndGet();
        }
    }
    /** Alternate useful distant coverage with final detail, keeping nearby work first. */
    private LodTile meshWorkTile(int cursor){
        int common=Math.min(workLeaves.size(),loadingPreviewWork.size());
        if(cursor<common*2)return (cursor&1)==0?workLeaves.get(cursor/2):loadingPreviewWork.get(cursor/2);
        return workLeaves.size()>common?workLeaves.get(cursor-common):loadingPreviewWork.get(cursor-common);
    }

    private long meshWorkPriority(LodTile tile){
        if(aimed(tile.key))return 0;
        double priority=tileDistance(tile);
        if(selectedZoomed&&!Double.isFinite(tile.workPriority))priority+=1_000_000;
        if(loadingMeshTiles.contains(tile.key)){
            // Keep final detail physically near the player first. Above that
            // band, useful coverage precedes imperceptible distant refinement.
            double vertical=altitudeGap();
            priority=Math.min(priority,Math.sqrt(Math.max(0,nearFour*nearFour-vertical*vertical)));
        }
        return (long)priority;
    }

    private void processMeshResults() {
        processMeshResults(3_000_000L,(LodLoading.turbo()?32:8)<<20);
    }

    private int processMeshResults(long slice,int byteLimit) {
        long now=System.nanoTime();
        if(now<nextGpuUploadRetryNanos||slice<=0||byteLimit<=0)return 0;
        long deadline=now+Math.max(0,Math.min(slice,workLimit(4_500_000L)-frameWorkNanos));
        int bytes = 0;
        LodMesher.Result res;
        while (bytes<byteLimit && System.nanoTime()<deadline && (res=meshResults.poll())!=null) {
            boolean requeued = false;
            try {
                LodTile t = store.tiles.get(res.key);
                if(res instanceof LodMesher.RetryResult retry&&(retry.owner!=t||retry.version!=retry.owner.meshInputVersion)){
                    // A different tile can reuse both key and version. It may already
                    // have another job pending; only release the original owner's flag.
                    retry.owner.meshPending=false;
                    if(retry.owner!=t&&uploadRetries!=null)forgetUploadFault(retry.owner);
                    wakeMeshRequests();continue;
                }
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
                boolean promoted = (generationLeaves.contains(t.key) || loadingMeshTiles.contains(t.key) || aimed(t.key))
                        && !t.covered && !completeBefore;
                int previousVertices = t.gpuVertexCount;
                long previousBounds = t.meshBoundsRevision;
                UploadOutcome outcome=attemptMeshUpload(t,res);
                if(outcome==UploadOutcome.REJECTED)continue;
                if(outcome==UploadOutcome.DEFERRED){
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
                t.meshedSourceVersion=res.sourceVersion;
                t.waveEdges=res.waveEdges;
                t.meshGood = res.good;
                t.meshComplete = res.complete;
                if(LodAimTrace.active!=null)LodAimTrace.active.upload(t);
                // An incomplete mesh can cover a different subset of native columns
                // even when the published list and fallback quadrants stay identical.
                if((!completeBefore||!t.hasMesh()||!t.meshGood||!t.meshComplete)&&drawTileKeys.contains(t.key))
                    maskRevision=Long.MIN_VALUE;
                if(promoted&&t.meshGood&&t.meshComplete)++drawPromotionRevision;
                if(aimed(t.key)&&t.meshGood&&t.meshComplete){
                    aimPromotion=true;
                    // An owner already in the global list updates in
                    // place. No new graft needed for its upload alone.
                    if(surfaceBase==null||!surfaceBase.keys.contains(t.key))surfaceDirty=true;
                }
                bytes += res.dataLength;
                if (t.meshedVersion != t.meshInputVersion) wakeMeshRequests();
            } finally {
                if (!requeued) {
                    res.releasePayload();
                    meshInFlight.decrementAndGet();
                }
            }
        }
        return bytes;
    }

    /** Visibility depends on published geometry, independent of GPU addresses and staging. */
    void drawGeometryChanged(LodTile tile,int oldVertices,long oldBounds){
        if((tile.gpuVertexCount!=oldVertices || tile.gpuVertexCount>0&&tile.meshBoundsRevision!=oldBounds)
                &&drawTileKeys.contains(tile.key))++drawGeometryRevision;
    }

    private boolean neededMeshResult(LodTile tile){
        if(aimed(tile.key)||loadingMeshTiles.contains(tile.key))return true;
        return !blockedRefinement.contains(tile.key)
                &&(generationLeaves.contains(tile.key)||drawTileKeys.contains(tile.key));
    }

    private boolean gpuMeshPinned(LodTile tile){
        long key=tile.key;
        if(aimed(key))return true;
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
    public static void render(FloatBuffer modelView, FloatBuffer gameProj, double eyeX, double eyeY, double eyeZ,
                              double cameraX, double cameraY, double cameraZ, float nativeYOffset) {
        LodManager m = instance;
        if (m == null || !Config.lodEnabled || m.frameDrawn)
            return;
        long t0 = System.nanoTime();
        makamys.neodymium.benchmark.RendererGpuProfiler.Span phase = makamys.neodymium.benchmark.RendererGpuProfiler.begin("blocky-lod");
        try { m.renderImpl(modelView, gameProj, eyeX, eyeY, eyeZ, cameraX, cameraY, cameraZ,nativeYOffset); }
        finally { makamys.neodymium.benchmark.RendererGpuProfiler.end(phase);LodWorkTrace.end(LodWorkTrace.Op.RENDER,t0); }
        m.statRenderMicros = m.statRenderMicros * 0.95 + (System.nanoTime() - t0) / 1000.0 * 0.05;
    }

    private void serviceLoadingWork() {
        long entered=frameWorkNanos,offered=contactSubmissions;
        long advanced=0,uploaded=0;
        int earlyBytes=0;
        boolean ridge=aimPlan!=null&&aimWaves.feedingBelt(System.nanoTime())
                &&!loadingCoverage&&!awaitingJumpSelection&&!LodLoading.turbo()&&!retainedCachePressure();
        // Cold strip: finish work in flight first, before consuming more
        // sources or starting a global traversal. Use one shared byte and
        // time allowance across the two drains; always leave pressure room
        // for ordinary fallback / refresh. No independent GL context.
        if(ridge&&!meshResults.isEmpty()&&entered<workLimit(2_550_000L)){
            long begin=System.nanoTime();
            earlyBytes=processMeshResults(520_000L,2<<20);
            uploaded=System.nanoTime()-begin;
            frameWorkNanos+=uploaded;
        }
        // Make a coherent transfer before the next source batch can dirty
        // newly completed joins; this still honors the 48 ms swap cadence.
        if(ridge)publishIfDue(0);
        long normalBefore=mainQueue.normalCount();
        if(ridge&&!mainQueue.isEmpty()){
            // Drain completed contacts in a shared neighbor batch.
            // Ordinary callbacks always keep at least one poll in five.
            // Move application time forward within the frame; do not pay
            // for it a second time after the mesh workers have been fed.
            long slice=Math.min(aimBudget.applicationSlice(),workLimit(2_850_000L)-frameWorkNanos);
            if(slice>80_000L){
                long begin=System.nanoTime();
                drainMainQueue(begin+slice);
                advanced=System.nanoTime()-begin;
                frameWorkNanos+=advanced;
            }
        }
        if(ridge){
            feedFirstReads();
            streamFirstMeshes(true);
            feedBridges((int)(mainQueue.normalCount()-normalBefore));
        }
        publishIfDue(16_000_000L);
        if(!ridge)streamFirstMeshes(false);
        if(frameWorkNanos<workLimit(3_000_000L)){
            long begin=System.nanoTime();
            long slice=(aimPlan==null?600_000L:aimBudget.applicationSlice())-advanced;
            long deadline=begin+Math.min(slice,workLimit(3_000_000L)-frameWorkNanos);
            if(slice>0)drainMainQueue(deadline);
            frameWorkNanos+=System.nanoTime()-begin;
        }
        // Commit an already-finished selection before scheduling meshes/data so a completed
        // zoom tier never starves in phase 11 behind mesh/data work and feeds them immediately.
        if(selectionBuild!=null&&selectionBuild.phase==11&&frameWorkNanos<workLimit(2_800_000L)){
            long start=System.nanoTime();
            stepSelectionBuild(start+Math.min(1_000_000L,workLimit(3_500_000L)-frameWorkNanos),true);
            frameWorkNanos+=System.nanoTime()-start;
        }
        // Schedule completed tiles onto mesh workers BEFORE background selection and
        // GPU noise pump so meshExec never sits idle behind frame-budgeted tree work.
        if(frameWorkNanos<workLimit(3_500_000L)){
            long begin=System.nanoTime();requestMeshes(System.currentTimeMillis());
            frameWorkNanos+=System.nanoTime()-begin;
        }
        if(frameWorkNanos<workLimit(3_500_000L)){
            long begin=System.nanoTime();
            requestData(System.currentTimeMillis());
            frameWorkNanos+=System.nanoTime()-begin;
        }
        if(selectionBuild!=null&&frameWorkNanos<workLimit(3_600_000L)){
            long start=System.nanoTime();
            long slice=extraAimWork&&aimPromotion?1_650_000L:1_000_000L;
            stepSelectionBuild(start+Math.min(slice,workLimit(4_000_000L)-frameWorkNanos),frameWorkNanos<workLimit(2_500_000L));
            frameWorkNanos+=System.nanoTime()-start;
        }
        if(cacheDir!=null&&(currentCacheSave!=null||!cacheSaves.isEmpty())){
            long begin=System.nanoTime();
            processCacheSaves(begin+Math.max(0,Math.min(250_000L,workLimit(4_500_000L)-frameWorkNanos)),false);
            LodWorkTrace.end(LodWorkTrace.Op.CACHE,begin);
            long elapsed=System.nanoTime()-begin;frameWorkNanos+=elapsed;
            maxCacheSnapshotMicros=Math.max(maxCacheSnapshotMicros,elapsed/1000d);
        }
        if(ridge)processMeshResults(3_000_000L-uploaded,(8<<20)-earlyBytes);
        else processMeshResults();
        publishIfDue(0);
        if(LodWorkTrace.ENABLED&&LodAimTrace.active!=null)
            LodAimTrace.active.pump(ridge,entered,uploaded,advanced,contactSubmissions-offered,meshInFlight.get(),
                    contactStream.pending(),frameWorkNanos,statSamplesApplied,mainQueue.delivered(),surfacePublishes,bridgeSamples);
        if(frameWorkNanos<workLimit(4_000_000L)){
            long begin=System.nanoTime();
            gpu.maintain(begin+Math.min(200_000L,workLimit(4_000_000L)-frameWorkNanos));
            frameWorkNanos+=System.nanoTime()-begin;
        }
    }

    private void renderImpl(FloatBuffer modelView, FloatBuffer gameProj, double eyeX, double eyeY, double eyeZ,
                            double cameraX, double cameraY, double cameraZ, float nativeYOffset) {
        if (frameDrawn)
            return;
        frameDrawn = true;
        lastEyeX=eyeX;lastEyeY=eyeY;lastEyeZ=eyeZ;
        double zoom = LodZoom.magnification();
        view.update(modelView,gameProj,Minecraft.getMinecraft().displayWidth,Minecraft.getMinecraft().displayHeight,zoom);
        double requestedZoom=LodZoom.requested();
        boolean wheel=requestedZoom!=lastRequestedZoom&&lastRequestedZoom>1.05&&requestedZoom>1.05;
        if(requestedZoom!=lastRequestedZoom){
            boolean wasZoom=lastRequestedZoom>1.05,isZoom=requestedZoom>1.05;
            lastRequestedZoom=requestedZoom;
            if(wasZoom!=isZoom||isZoom){surfaceDirty=true;selectionDirty=true;}
        }
        if(Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY || aimPlan!=null||panSurfaces.size()>0)
            prepareAim(eyeX,eyeY,eyeZ,wheel);
        if(zoomStillSince!=0 || Config.lodLoadingSpeed>=LodLoading.ZOOM_BURST)
            updateZoomDispatch(System.nanoTime(),view.revision(),cameraX,cameraY,cameraZ,
                    LodLoading.boostZoom(zoomDetailLimit,LodZoom.requested(),generationHeight)
                            && !loadingCoverage && zoomRefinementPending());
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

        // Relative rays can start at three heights because native terrain, LOD
        // solids and LOD water use different offsets. Check both extremes.
        double nativeEyeY=cameraY-nativeYOffset;
        double highestEyeY=Math.max(cameraY,nativeEyeY+.001f);
        boolean canCullHorizon=WorldCurvature.radiusAtEye(eyeY)==0&&horizon.matches(cameraX,highestEyeY,cameraZ)
                && canCullHorizon(cameraX,nativeEyeY,cameraZ,(LodHooks.RenderView)Minecraft.getMinecraft().renderGlobal);
        if (canCullHorizon) {
            ++horizonDrawReadyFrames;
            if (!horizon.matchesStationary(cameraX,nativeEyeY,cameraZ)) ++horizonDrawExpandedFrames;
        } else if (horizon.matches(cameraX,nativeEyeY,cameraZ)) ++horizonDrawBlockedFrames;
        long visibilityStart=LodWorkTrace.begin();
        updateVisibility(canCullHorizon);
        horizonDrawProvenTilesTotal+=statHorizonCulled;
        LodWorkTrace.end(LodWorkTrace.Op.VISIBILITY,visibilityStart);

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
        long drawStart=LodWorkTrace.begin();
        float linearFogStrength=LodSettings.fullWorld()
                ?loadingFog.fullWorldLinearStrength(Config.lodLoadingFog,LodSettings.radius()):1;
        gpu.draw(visible, modelView, proj, gameProj,
                (float) (anchorX - eyeX), (float) -eyeY, (float) (anchorZ - eyeZ),
                fogColor, fogStart, fogEndGl, fogMode, fogDensity, fogOn, linearFogStrength, sky,
                anchorX >> 4, anchorZ >> 4, camCx, camCz, realFar, flatProfile!=null, nativeYOffset-0.001f,visibilityRevision,
                selectedGlobeReady && globeSelectionStillMatches() && coverage >= LodSettings.radius()
                        && !hasUnpublishedDemand());
        if(LodAimTrace.active!=null)LodAimTrace.active.frame(drawTileKeys,visible,visibilityRevision,mainQueue.size(),
                statSamplesApplied,aimRequests,aimQueueDeferrals,extraAimWork,zoomDetailLimit);
        if(initialDrawSeconds<0&&gpu.submittedVertices>0)initialDrawSeconds=(System.nanoTime()-createdNanos)/1e9;
        LodWorkTrace.end(LodWorkTrace.Op.DRAW,drawStart);
    }

    // ------------------------------------------------------------------------------------------------

    private final LodDetailLegend detailLegend=new LodDetailLegend();

    public static void drawDetailLegend(Minecraft mc){
        LodManager m=instance;
        if(m==null || !m.gpuReady || !m.frameDrawn || !Config.lodEnabled || !LodLoading.detailColors
                || DEBUG_NO_DRAW || mc.currentScreen!=null)return;
        m.detailLegend.draw(mc,m.visible);
    }

    void updateVisibility(boolean canCullHorizon) {
        if(!visibilityState.reuse(drawTilesRevision,drawGeometryRevision,frustumCache.revision(),horizon,horizon.drawRevision(),canCullHorizon)){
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
            if(!sameVisibility||visible.size()!=previousVisible.size())
                panSurfaces.onFrustum(drawTileKeys,visible);
            if(!sameVisibility||visible.size()!=previousVisible.size()||visibleMaskRevision!=drawMaskRevision)++visibilityRevision;
            visibleMaskRevision=drawMaskRevision;
            frameWorkNanos+=horizonQuerySpent;
            visibilityState.record(drawTilesRevision,drawGeometryRevision,frustumCache.revision(),horizon,horizon.drawRevision(),canCullHorizon,horizonQueriesDeferred==deferredBefore);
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
        detailLegend.destroy();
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

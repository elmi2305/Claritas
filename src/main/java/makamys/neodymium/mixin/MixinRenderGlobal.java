package makamys.neodymium.mixin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import makamys.neodymium.Neodymium;
import makamys.neodymium.lod.*;
import net.minecraft.src.*;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;
import makamys.neodymium.renderer.WorldCurvature;

@Mixin(RenderGlobal.class)
public abstract class MixinRenderGlobal implements LodHooks.RenderView, makamys.neodymium.benchmark.BenchmarkHooks.RenderView {
    @Shadow public WorldRenderer[] sortedWorldRenderers;
    @Shadow private WorldRenderer[] worldRenderers;
    @Shadow private WorldClient theWorld;
    @Shadow private Minecraft mc;
    @Shadow private RenderList[] allRenderLists;
    @Shadow public abstract void renderAllRenderLists(int pass, double partialTick);
    @Shadow private int renderChunksWide, renderChunksDeep, renderChunksTall;
    @Shadow private int minBlockX, minBlockZ, maxBlockX, maxBlockZ;
    @Shadow public int renderersLoaded, renderersBeingClipped, renderersBeingRendered, renderersBeingOccluded, renderersSkippingRenderPass;
    @Shadow private int countEntitiesTotal, countEntitiesRendered;
    @Shadow private int countLivingEntitiesTotal, countLivingEntitiesRendered;
    @Shadow private int countItemEntitiesTotal, countItemEntitiesRendered;
    @Shadow private int countOtherEntitiesTotal, countOtherEntitiesRendered;
    @Shadow private List<WorldRenderer> worldRenderersToUpdate;
    @Unique private static final boolean CLARITAS$ZOOMED_ENTITIES = Boolean.parseBoolean(System.getProperty("neodymium.lod.zoomedEntities", "true"));
    @Unique private final double[] claritas$lastView = new double[27];
    @Unique private final WorldCurvature.Position claritas$curvedEntityCenter=new WorldCurvature.Position();
    @Unique private final NativeClipQueue<WorldRenderer> claritas$dirtyClips=new NativeClipQueue<>();
    @Unique private final NativeClipVolume claritas$clipVolume = new NativeClipVolume();
    @Unique private boolean claritas$clipVolumeInitialized;
    @Unique private int claritas$clipVolumeClass;
    @Unique private long claritas$clipVolumeReuses;
    @Unique private boolean claritas$fullClip=true;
    @Unique private long claritas$clipFullPasses,claritas$clipDirtyVisits;
    @Unique private long claritas$clipViewStamp;
    @Unique private float claritas$clipCurvature;
    @Unique private double claritas$clipEyeHeight;
    @Unique private NativeSectionStats<WorldRenderer> claritas$sectionStats;
    @Unique private long claritas$viewRevision;
    @Unique private long claritas$submittedTerrain = -1, claritas$submittedView = -1;
    @Unique private final RenderList[][] claritas$cachedLists = new RenderList[4][4];
    @Unique private final int[] claritas$cachedCounts = new int[4];
    @Unique private int claritas$opaqueSkipped, claritas$opaqueClipped;
    @Unique private RenderList[] claritas$legacyLists;
    @Unique private LodPendingSections claritas$pendingSections;
    @Unique private int claritas$occlusionBatchDepth;
    @Unique private long claritas$occlusionBatches,claritas$occlusionQueueVisits,claritas$indexedOcclusionQueries;
    @Unique private long claritas$nativeRebuildCalls,claritas$nativeRebuiltSections,claritas$nativeBudgetYields,claritas$nativeRebuildMaxMicros;
    @Unique private WorldRenderer[] claritas$rebuildCandidates;
    @Unique private long[] claritas$rebuildPriorities;
    @Unique private ArrayList<WorldRenderer> claritas$nearRebuilds;

    @Override public void claritas$queueClip(WorldRenderer section){
        if(claritas$dirtyClips!=null)claritas$dirtyClips.add(section);else claritas$fullClip=true;
        if(claritas$sectionStats!=null)claritas$sectionStats.changed(section);
    }

    @Override public void claritas$beginOcclusionBatch(){
        if(claritas$occlusionBatchDepth++!=0)return;
        ++claritas$occlusionBatches;claritas$occlusionQueueVisits+=worldRenderersToUpdate.size();
        if(claritas$pendingSections==null)claritas$pendingSections=new LodPendingSections();
        claritas$pendingSections.clear();
        for(WorldRenderer renderer:worldRenderersToUpdate)
            if(renderer!=null&&renderer.needsUpdate)claritas$pendingSections.add(renderer.posX>>4,renderer.posY>>4,renderer.posZ>>4);
        if(Neodymium.isActive())Neodymium.renderer.appendPendingSections(claritas$pendingSections);
    }
    @Override public void claritas$endOcclusionBatch(){
        if(claritas$occlusionBatchDepth<=0)throw new IllegalStateException("No native occlusion batch");
        --claritas$occlusionBatchDepth;
    }

    @Override
    public int claritas$pendingRebuilds() {
        if(LodManager.nativeBeyondView() && LodManager.visualReady())return 0;
        int pending = 0;
        for (WorldRenderer renderer : worldRenderersToUpdate)
            if (renderer != null && renderer.needsUpdate && renderer.isInFrustum) ++pending;
        if(Neodymium.isActive())pending+=Neodymium.renderer.pendingGpuUploads();
        return pending;
    }
    @Override
    public java.util.Map<String, Object> claritas$entityRenderCounts() {
        java.util.Map<String, Object> counts = new java.util.LinkedHashMap<>();
        counts.put("total", countEntitiesTotal); counts.put("rendered", countEntitiesRendered);
        counts.put("livingTotal", countLivingEntitiesTotal); counts.put("livingRendered", countLivingEntitiesRendered);
        counts.put("itemsTotal", countItemEntitiesTotal); counts.put("itemsRendered", countItemEntitiesRendered);
        counts.put("otherTotal", countOtherEntitiesTotal); counts.put("otherRendered", countOtherEntitiesRendered);
        counts.put("savedProxySnapshot", SavedEntityProxies.snapshotSize());
        counts.put("savedProxyVisitedSkipped", SavedEntityProxies.visitedSkipped());
        counts.put("savedProxyRendered", SavedEntityProxies.lastDrawn());
        counts.put("savedProxyScanPending", SavedEntityProxies.scanPending());
        counts.put("savedProxyScannedRegions", SavedEntityProxies.scannedRegions());
        counts.put("savedProxyScanMillis", SavedEntityProxies.scanMillis());
        counts.put("savedProxyScanRadius", SavedEntityProxies.scanRadius());
        return counts;
    }

    /** A zoom-qualified loaded entity can outlive the chunk containing its world position. */
    @Redirect(method = "renderEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/src/WorldClient;blockExists(III)Z"))
    private boolean claritas$allowZoomedDistantEntity(net.minecraft.src.WorldClient world, int x, int y, int z) {
        if (world.blockExists(x, y, z)) return true;
        if (!CLARITAS$ZOOMED_ENTITIES || !LodManager.isActive() || LodZoom.magnification() <= 1.05) return false;
        return x >= -30_000_000 && x < 30_000_000 && z >= -30_000_000 && z < 30_000_000;
    }

    @ModifyArg(method = "renderEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/src/ICamera;isBoundingBoxInFrustum(Lnet/minecraft/src/AxisAlignedBB;)Z"), index = 0)
    private AxisAlignedBB claritas$curveEntityFrustumBox(AxisAlignedBB box) {
        if (!LodManager.isActive()) return box;
        return WorldCurvature.curveBounds(box, RenderManager.renderPosX, RenderManager.renderPosY, RenderManager.renderPosZ,
                claritas$curvedEntityCenter);
    }
    @Inject(method = "renderEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/src/RenderHelper;enableStandardItemLighting()V"))
    private void claritas$renderSavedEntities(Vec3 view, ICamera camera, float partial, CallbackInfo ci) {
        int drawn = SavedEntityProxies.render(mc, camera, partial);
        countEntitiesTotal += drawn; countEntitiesRendered += drawn;
        countOtherEntitiesTotal += drawn; countOtherEntitiesRendered += drawn;
    }
    @Override
    public boolean claritas$occlusionReady(){
        if(Neodymium.isActive()&&Neodymium.renderer.pendingGpuUploads()!=0)return false;
        // Occluder proofs use block data. Wait for the complete native snapshot,
        // including off-screen sections, so a newly solid voxel cannot hide
        // distant terrain before its enclosing native surface has been rebuilt.
        for(WorldRenderer renderer:worldRenderersToUpdate)
            if(renderer!=null&&renderer.needsUpdate)return false;
        return true;
    }

    @Override
    public boolean claritas$occlusionColumnReady(int cx,int cz){
        // A neighboring new solid can remove this column's shared boundary
        // face before the neighbor's replacement arrives. Require the complete
        // adjacent ring, including off-screen sections and deferred uploads.
        if(Neodymium.isActive()&&Neodymium.renderer.hasPendingGpuColumnNear(cx,cz))return false;
        for(WorldRenderer renderer:worldRenderersToUpdate)
            if(renderer!=null&&renderer.needsUpdate&&Math.abs((long)(renderer.posX>>4)-cx)<=1&&Math.abs((long)(renderer.posZ>>4)-cz)<=1)return false;
        return true;
    }

    @Override
    public boolean claritas$occlusionColumnReady(int cx,int cz,int minY,int maxY){
        return claritas$occlusionVolumeReady(cx-1,cx+1,cz-1,cz+1,minY,maxY);
    }

    @Override
    public boolean claritas$occlusionVolumeReady(int minCx,int maxCx,int minCz,int maxCz,int minY,int maxY){
        if(maxCx<minCx||maxCz<minCz||maxY<=minY)return false;
        if(claritas$occlusionBatchDepth>0){++claritas$indexedOcclusionQueries;return !claritas$pendingSections.blocked(minCx,maxCx,minCz,maxCz,minY,maxY);}
        if(Neodymium.isActive()&&Neodymium.renderer.hasPendingGpuVolume(minCx,maxCx,minCz,maxCz,minY,maxY))return false;
        long low=(long)minY-1,high=(long)maxY+1;
        for(WorldRenderer renderer:worldRenderersToUpdate)
            if(renderer!=null&&renderer.needsUpdate&&(long)renderer.posY+16>low&&renderer.posY<high
                    &&(renderer.posX>>4)>=minCx&&(renderer.posX>>4)<=maxCx
                    &&(renderer.posZ>>4)>=minCz&&(renderer.posZ>>4)<=maxCz)return false;
        return true;
    }

    @Override
    public java.util.Map<String, Object> claritas$rendererStatistics() {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("backend", makamys.neodymium.benchmark.BenchmarkHooks.backend());
        result.put("terrainRevision", LodHooks.terrainRevision);
        result.put("viewRevision", claritas$viewRevision);
        result.put("nativeStatsPolicy","direct-opaque-clip-updates-v3");
        if(claritas$sectionStats!=null){result.put("nativeStatsFullPasses",claritas$sectionStats.fullPasses);result.put("nativeStatsSectionVisits",claritas$sectionStats.sectionVisits);result.put("nativeStatsIndexed",claritas$sectionStats.indexed());}
        result.put("nativeClipPolicy","changed-sections-and-volume-v2");
        result.put("nativeClipViewChanges",claritas$clipViewStamp);
        result.put("nativeClipFullPasses",claritas$clipFullPasses);
        result.put("nativeClipDirtyVisits",claritas$clipDirtyVisits);
        result.put("nativeClipVolumeReuses",claritas$clipVolumeReuses);
        result.put("nativeOcclusionQueryVersion","batched-sections-v1");
        result.put("nativeOcclusionBatches",claritas$occlusionBatches);
        result.put("nativeOcclusionQueueVisits",claritas$occlusionQueueVisits);
        result.put("nativeOcclusionIndexedQueries",claritas$indexedOcclusionQueries);
        result.put("nativeRebuildCalls",claritas$nativeRebuildCalls);
        result.put("nativeRebuiltSections",claritas$nativeRebuiltSections);
        result.put("nativeRebuildBudgetYields",claritas$nativeBudgetYields);
        result.put("nativeRebuildMaxMicros",claritas$nativeRebuildMaxMicros);
        if(makamys.neodymium.renderer.NativeWorkTrace.ENABLED)result.put("nativeWorkDiagnostics",makamys.neodymium.renderer.NativeWorkTrace.snapshot());
        return result;
    }

    @Inject(method = "renderSortedRenderers", at = @At("HEAD"), cancellable = true)
    private void claritas$submit(int start, int end, int pass, double partialTick, CallbackInfoReturnable<Integer> cir) {
        if (Neodymium.isActive()) {
            cir.setReturnValue(Neodymium.renderer.preRenderSortedRenderers(pass, partialTick, sortedWorldRenderers));
        } else if (!mc.gameSettings.advancedOpengl && start == 0 && end == sortedWorldRenderers.length) {
            cir.setReturnValue(claritas$submitCachedLists(pass, partialTick));
        } else {
            // Query-driven rendering owns its original lists and visibility results.
            if (claritas$legacyLists != null) allRenderLists = claritas$legacyLists;
            claritas$submittedTerrain = -1;
        }
    }

    @Unique
    private int claritas$submitCachedLists(int pass, double partialTick) {
        if (claritas$legacyLists == null) claritas$legacyLists = allRenderLists;
        if (claritas$submittedTerrain != LodHooks.terrainRevision || claritas$submittedView != claritas$viewRevision) {
            claritas$opaqueSkipped = claritas$opaqueClipped = 0;
            for (int p = 0; p < 4; p++) {
                RenderList[] lists = claritas$cachedLists[p];
                int groups = 0;
                claritas$cachedCounts[p] = 0;
                for (int i = 0; i < lists.length; i++) {
                    if (lists[i] == null) lists[i] = new RenderList();
                    lists[i].func_78421_b();
                }
                for (WorldRenderer section : sortedWorldRenderers) {
                    if (section.skipRenderPass[p]) {
                        if (p == 0) claritas$opaqueSkipped++;
                        continue;
                    }
                    if (!section.isInFrustum) {
                        if (p == 0) claritas$opaqueClipped++;
                        continue;
                    }
                    int list = section.getGLCallListForPass(p);
                    if (list < 0) continue;
                    int group = 0;
                    while (group < groups && !lists[group].func_78418_a(section.posXMinus, section.posYMinus, section.posZMinus)) group++;
                    if (group == groups) lists[groups++].func_78422_a(section.posXMinus, section.posYMinus, section.posZMinus, 0, 0, 0);
                    lists[group].func_78420_a(list);
                    claritas$cachedCounts[p]++;
                }
            }
            claritas$submittedTerrain = LodHooks.terrainRevision;
            claritas$submittedView = claritas$viewRevision;
        }
        allRenderLists = claritas$cachedLists[pass];
        EntityLivingBase camera = mc.renderViewEntity;
        double x = camera.lastTickPosX + (camera.posX - camera.lastTickPosX) * partialTick;
        double y = camera.lastTickPosY + (camera.posY - camera.lastTickPosY) * partialTick;
        double z = camera.lastTickPosZ + (camera.posZ - camera.lastTickPosZ) * partialTick;
        for (RenderList list : allRenderLists) ((LodHooks.DisplayList) list).claritas$setCamera(x, y, z);
        if (pass == 0) {
            renderersLoaded = sortedWorldRenderers.length;
            renderersBeingRendered = claritas$cachedCounts[0];
            renderersSkippingRenderPass = claritas$opaqueSkipped;
            renderersBeingClipped = claritas$opaqueClipped;
        }
        renderAllRenderLists(pass, partialTick);
        return claritas$cachedCounts[pass];
    }

    @Inject(method = "sortAndRender", at = @At(value = "INVOKE",
            target = "Ljava/util/Arrays;sort([Ljava/lang/Object;Ljava/util/Comparator;)V", shift = At.Shift.AFTER))
    private void claritas$invalidateSort(EntityLivingBase camera, int pass, double partialTick, CallbackInfoReturnable<Integer> cir) {
        ++LodHooks.terrainRevision;
    }

    @Inject(method = "renderAllRenderLists", at = @At("HEAD"), cancellable = true)
    private void claritas$replay(int pass, double partialTick, CallbackInfo ci) {
        if (Neodymium.isActive()) {
            Neodymium.renderer.replayRenderPass(pass, partialTick);
            ci.cancel();
        }
    }

    @Inject(method = {"loadRenderers", "deleteAllDisplayLists"}, at = @At("HEAD"))
    private void claritas$reset(CallbackInfo ci) {
        claritas$dirtyClips.clear();claritas$fullClip=true;
        if(claritas$sectionStats!=null)claritas$sectionStats.clear();
        Neodymium.destroyRenderer();
        LodManager.onWorldChanged(null);
        ++LodHooks.terrainRevision;
    }

    @Inject(method={"loadRenderers","deleteAllDisplayLists"},at=@At("RETURN"))
    private void claritas$resetClips(CallbackInfo ci){
        // Teardown itself invokes section release hooks. Do not retain that old
        // world through their notifications, even if no later frame is rendered.
        claritas$dirtyClips.clear();claritas$fullClip=true;
        if(claritas$sectionStats!=null)claritas$sectionStats.clear();
    }

    @Redirect(method = "sortAndRender", at = @At(value = "FIELD", target = "Lnet/minecraft/src/RenderGlobal;occlusionEnabled:Z", opcode = org.objectweb.asm.Opcodes.GETFIELD))
    private boolean claritas$legacyOcclusion(RenderGlobal renderer) {
        return renderer.occlusionEnabled && !Neodymium.isActive();
    }

    @Inject(method = "clipRenderersByFrustum", at = @At("HEAD"), cancellable = true)
    private void claritas$clip(ICamera camera, float partialTick, CallbackInfo ci) {
        if(worldRenderers==null||!Neodymium.isActive()&&mc.gameSettings.advancedOpengl){
            claritas$dirtyClips.clear();claritas$fullClip=true;return;
        }
        boolean changed = !(camera instanceof LodHooks.Frustum frustum) || frustum.claritas$snapshot(claritas$lastView);
        double eyeHeight = mc.renderViewEntity != null ? mc.renderViewEntity.getEyeHeight() : 0.0;
        float curvature=WorldCurvature.radiusAtEye(claritas$lastView[1]+eyeHeight);
        changed |= curvature != claritas$clipCurvature || (curvature > 0 && eyeHeight != claritas$clipEyeHeight);
        claritas$clipCurvature=curvature;
        claritas$clipEyeHeight=eyeHeight;
        if(changed)++claritas$clipViewStamp;
        boolean trackVolume = curvature==0 && camera instanceof LodHooks.Frustum && Neodymium.isActive() && LodManager.nativeBeyondView();
        if (!trackVolume) claritas$clipVolumeInitialized = false;
        boolean reuseVolume = changed && claritas$clipVolumeInitialized && claritas$clipVolumeClass != 0
                && claritas$clipVolume.classify(claritas$lastView) == claritas$clipVolumeClass;
        boolean membershipChanged=false;
        if(claritas$fullClip || changed && !reuseVolume){
            ++claritas$clipFullPasses;
            if (trackVolume) claritas$clipVolume.clear();
            for (WorldRenderer section : worldRenderers) {
                if (trackVolume) claritas$clipVolume.include(section.rendererBoundingBox);
                membershipChanged|=claritas$clipSection(section,camera);
            }
            claritas$dirtyClips.clear();claritas$fullClip=false;
            claritas$clipVolumeInitialized = trackVolume;
        }else{
            if (reuseVolume) ++claritas$clipVolumeReuses;
            WorldRenderer section;
            while((section=claritas$dirtyClips.poll())!=null){
                // A relocation can extend the old enclosure. Test the changed
                // section independently before using the enlarged bound next time.
                if (claritas$clipVolumeInitialized) claritas$clipVolume.include(section.rendererBoundingBox);
                ++claritas$clipDirtyVisits;membershipChanged|=claritas$clipSection(section,camera);
            }
        }
        claritas$clipVolumeClass = claritas$clipVolumeInitialized ? claritas$clipVolume.classify(claritas$lastView) : 0;
        if(membershipChanged)++claritas$viewRevision;
        ci.cancel();
    }

    @Unique private boolean claritas$clipSection(WorldRenderer section,ICamera camera){
        if(section.skipAllRenderPasses())return false;
        boolean visible=section.isInFrustum;
        ((LodHooks.Section)section).claritas$clip(camera,claritas$clipViewStamp);
        boolean changed=visible!=section.isInFrustum;
        // The opaque statistics classify skipped sections independently of
        // frustum membership. Rebuild notifications track changes to that pass.
        if(changed&&!section.skipRenderPass[0]&&claritas$sectionStats!=null)
            claritas$sectionStats.opaqueVisibilityChanged(section,section.isInFrustum);
        return changed;
    }

    @Inject(method = "updateRenderers", at = @At("HEAD"), cancellable = true)
    private void claritas$rebuild(EntityLivingBase camera, boolean visibleOnly, CallbackInfoReturnable<Boolean> cir) {
        if (!Neodymium.isActive()) return;
        if (worldRenderersToUpdate.isEmpty() || LodManager.nativeBeyondView()) {
            cir.setReturnValue(true);
            return;
        }
        long allowance=LodManager.nativeRebuildAllowance();
        if(allowance==0){++claritas$nativeBudgetYields;cir.setReturnValue(true);return;}
        boolean frameAlreadyWorked=allowance<makamys.neodymium.lod.LodLoading.nativeBudget();
        long rebuildStart=System.nanoTime(),deadline=rebuildStart+allowance;
        if (claritas$rebuildCandidates == null) {
            claritas$rebuildCandidates = new WorldRenderer[8];
            claritas$rebuildPriorities = new long[8];
            claritas$nearRebuilds = new ArrayList<>();
        }
        WorldRenderer[] candidates = claritas$rebuildCandidates;
        long[] priorities = claritas$rebuildPriorities;
        List<WorldRenderer> near = claritas$nearRebuilds;
        int candidateCount = 0;
        int size = worldRenderersToUpdate.size();
        for (int i = 0; i < size; i++) {
            WorldRenderer section = worldRenderersToUpdate.get(i);
            if (section == null || !section.needsUpdate) continue;
            if (visibleOnly) {
                if (section.isInFrustum) near.add(section);
                continue;
            }
            float distance = section.distanceToEntitySquared(camera);
            if (distance <= 256) {
                near.add(section);
                continue;
            }
            // RenderSorter prefers in-frustum sections, then distance, then chunk index.
            // The bits of a nonnegative float are ordered by magnitude.
            long priority = (long)Float.floatToRawIntBits(distance) << 32 | Integer.toUnsignedLong(section.chunkIndex);
            if (section.isInFrustum) priority |= Long.MIN_VALUE;
            int slot = candidateCount;
            if (slot == candidates.length) {
                --slot;
                if (priority >= priorities[slot]) continue;
            } else {
                ++candidateCount;
            }
            while (slot > 0 && priority < priorities[slot - 1]) {
                candidates[slot] = candidates[slot - 1];
                priorities[slot] = priorities[slot - 1];
                --slot;
            }
            candidates[slot] = section;
            priorities[slot] = priority;
        }
        if (near.size() > 1) near.sort(new RenderSorter(camera)::doCompare);
        int rebuilt = 0;
        for (int i = near.size() - 1; i >= 0; --i) {
            if((rebuilt>0||frameAlreadyWorked)&&System.nanoTime()>=deadline)break;
            claritas$rebuildSection(near.get(i));++rebuilt;
        }
        for (int i = 0; i < candidateCount; ++i) {
            if ((rebuilt>0||frameAlreadyWorked)&&System.nanoTime()>=deadline) break;
            claritas$rebuildSection(candidates[i]);
            ++rebuilt;
        }
        near.clear();
        Arrays.fill(candidates, 0, candidateCount, null);
        worldRenderersToUpdate.removeIf(section -> section == null || !section.needsUpdate);
        ++claritas$nativeRebuildCalls;claritas$nativeRebuiltSections+=rebuilt;
        long rebuildEnd=System.nanoTime();claritas$nativeRebuildMaxMicros=Math.max(claritas$nativeRebuildMaxMicros,(rebuildEnd-rebuildStart)/1000);
        LodManager.chargeNativeRebuild(rebuildEnd-rebuildStart);
        if(!worldRenderersToUpdate.isEmpty()&&rebuildEnd>=deadline)++claritas$nativeBudgetYields;
        cir.setReturnValue(worldRenderersToUpdate.isEmpty()||LodManager.nativeRebuildAllowance()==0);
    }

    @Unique private void claritas$rebuildSection(WorldRenderer section){
        makamys.neodymium.renderer.NativeWorkTrace.Sample trace=makamys.neodymium.renderer.NativeWorkTrace.begin();
        try{section.updateRenderer();}
        finally{makamys.neodymium.renderer.NativeWorkTrace.end(makamys.neodymium.renderer.NativeWorkTrace.Stage.SECTION,trace,section.posX,section.posY,section.posZ);}
    }

    // Extend the native sky geometry. Other mods can still replace the draw calls with their own sky.
    @ModifyArgs(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/src/Tessellator;addVertex(DDD)V"))
    private void claritas$extendSkyPlane(Args vertex) {
        double scale = LodSettings.MAX_RADIUS / 256.0;
        vertex.set(0, (double) vertex.get(0) * scale);
        vertex.set(2, (double) vertex.get(2) * scale);
    }

    public long claritas$viewRevision() { return claritas$viewRevision; }
    public int claritas$columnCount() { return worldRenderers == null ? 0 : renderChunksWide * renderChunksDeep; }

    public Chunk claritas$chunk(int column) {
        if (theWorld == null || worldRenderers == null) return null;
        int index = column / renderChunksWide * renderChunksTall * renderChunksWide + column % renderChunksWide;
        WorldRenderer section = worldRenderers[index];
        return theWorld.getChunkFromChunkCoords(section.posX >> 4, section.posZ >> 4);
    }

    public boolean claritas$drawableColumn(Chunk chunk) {
        int cx = chunk.xPosition, cz = chunk.zPosition;
        int x = cx << 4, z = cz << 4;
        if (worldRenderers == null || x < minBlockX || x > maxBlockX || z < minBlockZ || z > maxBlockZ) return false;
        int ix = Math.floorMod(cx, renderChunksWide), iz = Math.floorMod(cz, renderChunksDeep);
        int high = Math.min(255, chunk.getTopFilledSegment() + 15) >> 4;
        for (int y = 0; y <= high; ++y) {
            WorldRenderer section = worldRenderers[(iz * renderChunksTall + y) * renderChunksWide + ix];
            if (section.posX != x || section.posZ != z || !((LodHooks.Section) section).claritas$drawable(chunk)) return false;
        }
        return true;
    }

    public void claritas$updateStats() {
        if(claritas$sectionStats==null)claritas$sectionStats=new NativeSectionStats<>(section -> section.chunkIndex);
        claritas$sectionStats.refresh(sortedWorldRenderers,section->section.skipRenderPass[0]?0:!section.isInFrustum?1:2);
        renderersLoaded=claritas$sectionStats.loaded();renderersBeingOccluded=0;
        renderersSkippingRenderPass=claritas$sectionStats.count(0);
        renderersBeingClipped=claritas$sectionStats.count(1);renderersBeingRendered=claritas$sectionStats.count(2);
    }
}

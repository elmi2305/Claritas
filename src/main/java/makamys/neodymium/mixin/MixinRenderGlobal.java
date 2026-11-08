package makamys.neodymium.mixin;

import java.util.ArrayList;
import java.util.List;
import makamys.neodymium.Neodymium;
import makamys.neodymium.lod.*;
import net.minecraft.src.*;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Mixin(RenderGlobal.class)
public abstract class MixinRenderGlobal implements LodHooks.RenderView {
    @Shadow public WorldRenderer[] sortedWorldRenderers;
    @Shadow private WorldRenderer[] worldRenderers;
    @Shadow private WorldClient theWorld;
    @Shadow private Minecraft mc;
    @Shadow private RenderList[] allRenderLists;
    @Shadow public abstract void renderAllRenderLists(int pass, double partialTick);
    @Shadow private int renderChunksWide, renderChunksDeep, renderChunksTall;
    @Shadow private int minBlockX, minBlockZ, maxBlockX, maxBlockZ;
    @Shadow public int renderersLoaded, renderersBeingClipped, renderersBeingRendered, renderersBeingOccluded, renderersSkippingRenderPass;
    @Shadow private List<WorldRenderer> worldRenderersToUpdate;
    @Unique private final double[] claritas$lastView = new double[27];
    @Unique private long claritas$clipRevision = -1;
    @Unique private long claritas$viewRevision;
    @Unique private long claritas$submittedTerrain = -1, claritas$submittedView = -1;
    @Unique private final RenderList[][] claritas$cachedLists = new RenderList[4][4];
    @Unique private final int[] claritas$cachedCounts = new int[4];
    @Unique private int claritas$opaqueSkipped, claritas$opaqueClipped;
    @Unique private RenderList[] claritas$legacyLists;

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
        Neodymium.destroyRenderer();
        LodManager.onWorldChanged(null);
        ++LodHooks.terrainRevision;
    }

    @Redirect(method = "sortAndRender", at = @At(value = "FIELD", target = "Lnet/minecraft/src/RenderGlobal;occlusionEnabled:Z", opcode = org.objectweb.asm.Opcodes.GETFIELD))
    private boolean claritas$legacyOcclusion(RenderGlobal renderer) {
        return renderer.occlusionEnabled && !Neodymium.isActive();
    }

    @Inject(method = "clipRenderersByFrustum", at = @At("HEAD"), cancellable = true)
    private void claritas$clip(ICamera camera, float partialTick, CallbackInfo ci) {
        if (worldRenderers == null || !Neodymium.isActive() && mc.gameSettings.advancedOpengl) return;
        boolean changed = !(camera instanceof LodHooks.Frustum frustum) || frustum.claritas$snapshot(claritas$lastView);
        if (changed || claritas$clipRevision != LodHooks.terrainRevision) {
            boolean membershipChanged = false;
            for (WorldRenderer section : worldRenderers) {
                if (section.skipAllRenderPasses()) continue;
                boolean visible = section.isInFrustum;
                section.updateInFrustum(camera);
                membershipChanged |= visible != section.isInFrustum;
            }
            if (membershipChanged) ++claritas$viewRevision;
            claritas$clipRevision = LodHooks.terrainRevision;
        }
        ci.cancel();
    }

    @Inject(method = "updateRenderers", at = @At("HEAD"), cancellable = true)
    private void claritas$rebuild(EntityLivingBase camera, boolean visibleOnly, CallbackInfoReturnable<Boolean> cir) {
        if (!Neodymium.isActive()) return;
        if (LodManager.nativeBeyondView()) {
            cir.setReturnValue(true);
            return;
        }
        RenderSorter sorter = new RenderSorter(camera);
        WorldRenderer[] candidates = new WorldRenderer[8];
        List<WorldRenderer> near = new ArrayList<>();
        int size = worldRenderersToUpdate.size();
        for (int i = 0; i < size; i++) {
            WorldRenderer section = worldRenderersToUpdate.get(i);
            if (section == null || visibleOnly && !section.isInFrustum) continue;
            if (visibleOnly || section.distanceToEntitySquared(camera) <= 256) {
                near.add(section);
                worldRenderersToUpdate.set(i, null);
            } else {
                int slot = 0;
                while (slot < candidates.length && (candidates[slot] == null || sorter.doCompare(candidates[slot], section) <= 0)) ++slot;
                if (--slot >= 0) {
                    System.arraycopy(candidates, 1, candidates, 0, slot);
                    candidates[slot] = section;
                }
            }
        }
        near.sort(sorter);
        for (int i = near.size() - 1; i >= 0; --i) near.get(i).updateRenderer();
        long deadline = System.nanoTime() + 750_000L;
        int rebuilt = 0;
        for (int i = candidates.length - 1; i >= 0; --i) {
            WorldRenderer section = candidates[i];
            if (section == null) continue;
            if (rebuilt > 0 && (System.nanoTime() >= deadline || !section.isInFrustum)) break;
            section.updateRenderer();
            ++rebuilt;
        }
        worldRenderersToUpdate.removeIf(section -> section == null || !section.needsUpdate);
        cir.setReturnValue(worldRenderersToUpdate.isEmpty());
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

    public boolean claritas$drawableColumn(int cx, int cz, int minHeight, int maxHeight) {
        int x = cx << 4, z = cz << 4;
        if (worldRenderers == null || x < minBlockX || x > maxBlockX || z < minBlockZ || z > maxBlockZ) return false;
        Chunk chunk = theWorld.getChunkFromChunkCoords(cx, cz);
        if (chunk.isEmpty()) return false;
        int ix = Math.floorMod(cx, renderChunksWide), iz = Math.floorMod(cz, renderChunksDeep);
        int high = Math.min(255, Math.max(maxHeight, chunk.getTopFilledSegment() + 15)) >> 4;
        for (int y = Math.max(0, minHeight - 16) >> 4; y <= high; ++y) {
            WorldRenderer section = worldRenderers[(iz * renderChunksTall + y) * renderChunksWide + ix];
            if (section.posX != x || section.posZ != z || !((LodHooks.Section) section).claritas$drawable(chunk)) return false;
        }
        return true;
    }

    public void claritas$updateStats() {
        renderersLoaded = sortedWorldRenderers.length;
        renderersBeingRendered = renderersBeingClipped = renderersBeingOccluded = renderersSkippingRenderPass = 0;
        for (WorldRenderer section : sortedWorldRenderers) {
            if (section.skipRenderPass[0]) ++renderersSkippingRenderPass;
            else if (!section.isInFrustum) ++renderersBeingClipped;
            else ++renderersBeingRendered;
        }
    }
}

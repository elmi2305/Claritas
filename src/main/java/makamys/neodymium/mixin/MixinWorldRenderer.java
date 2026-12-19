package makamys.neodymium.mixin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import makamys.neodymium.Neodymium;
import makamys.neodymium.ducks.NeodymiumTessellator;
import makamys.neodymium.ducks.NeodymiumWorldRenderer;
import makamys.neodymium.lod.LodHooks;
import makamys.neodymium.renderer.ChunkMesh;
import makamys.neodymium.renderer.NeoRenderer;
import net.minecraft.src.*;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldRenderer.class)
public abstract class MixinWorldRenderer implements NeodymiumWorldRenderer, LodHooks.Section {
    @Shadow private static Tessellator tessellator;
    @Shadow private int glRenderList;
    @Shadow private boolean isInitialized;
    @Shadow private int bytesDrawn;
    @Shadow public World worldObj;
    @Shadow public int posX, posY, posZ;
    @Shadow public boolean needsUpdate;
    @Shadow public boolean[] skipRenderPass;
    @Shadow public boolean isInFrustum;
    @Shadow public AxisAlignedBB rendererBoundingBox;
    @Shadow public abstract void updateInFrustum(ICamera camera);
    @Unique private boolean claritas$clipValid,claritas$clipVisible;
    @Unique private long claritas$clipViewStamp;
    @Unique private AxisAlignedBB claritas$clipBox;
    @Unique private double claritas$clipMinX,claritas$clipMinY,claritas$clipMinZ,claritas$clipMaxX,claritas$clipMaxY,claritas$clipMaxZ;
    @Unique private final List<ChunkMesh> claritas$meshes = new ArrayList<>(Collections.nCopies(4, null));
    @Unique private final ChunkMesh[] claritas$publishedMeshes=new ChunkMesh[4];
    @Unique private ChunkMesh claritas$capture;
    @Unique private Chunk claritas$compiledChunk, claritas$buildingChunk;
    @Unique private long claritas$compiledVersion;
    @Unique private boolean claritas$building, claritas$suppressed;

    public List<ChunkMesh> nd$getChunkMeshes() { return claritas$meshes; }

    @Redirect(method="updateInFrustum",at=@At(value="INVOKE",
            target="Lnet/minecraft/src/ICamera;isBoundingBoxInFrustum(Lnet/minecraft/src/AxisAlignedBB;)Z"))
    private boolean claritas$clipCurvedSection(ICamera camera,AxisAlignedBB box){
        if(Neodymium.isActive() && camera instanceof LodHooks.Frustum frustum
                && Minecraft.getMinecraft().renderViewEntity != null){
            return frustum.claritas$curvedSectionVisible(box,Minecraft.getMinecraft().renderViewEntity.getEyeHeight());
        }
        return camera.isBoundingBoxInFrustum(box);
    }
    public void claritas$clip(ICamera camera,long viewStamp){
        AxisAlignedBB box=rendererBoundingBox;
        if(!claritas$clipValid||claritas$clipViewStamp!=viewStamp||box!=claritas$clipBox
                ||box!=null&&(box.minX!=claritas$clipMinX||box.minY!=claritas$clipMinY||box.minZ!=claritas$clipMinZ
                ||box.maxX!=claritas$clipMaxX||box.maxY!=claritas$clipMaxY||box.maxZ!=claritas$clipMaxZ)){
            updateInFrustum(camera);claritas$clipVisible=isInFrustum;claritas$clipValid=true;
            claritas$clipViewStamp=viewStamp;claritas$clipBox=box;
            if(box!=null){claritas$clipMinX=box.minX;claritas$clipMinY=box.minY;claritas$clipMinZ=box.minZ;
                claritas$clipMaxX=box.maxX;claritas$clipMaxY=box.maxY;claritas$clipMaxZ=box.maxZ;}
        }else isInFrustum=claritas$clipVisible;
    }
    public boolean nd$isDrawn() {
        for (boolean skipped : skipRenderPass) if (!skipped) return true;
        return false;
    }
    public void updateRendererSort() {}
    public void nd$suppressRenderPasses(boolean suppress) { claritas$suppressed = suppress; }
    public ChunkMesh nd$beginRenderPass(int pass) {
        if (claritas$suppressed) return null;
        ChunkMesh mesh = new ChunkMesh((WorldRenderer) (Object) this, pass);
        ((NeodymiumTessellator) tessellator).nd$setCaptureTarget(mesh);
        return mesh;
    }
    public void nd$endRenderPass(ChunkMesh mesh) {
        ((NeodymiumTessellator) tessellator).nd$setCaptureTarget(null);
        if (mesh != null) mesh.finishConstruction();
    }
    public boolean claritas$drawable(Chunk chunk) {
        if(!isInitialized||claritas$compiledVersion==0||claritas$compiledChunk!=chunk)return false;
        if(Neodymium.isActive())for(ChunkMesh mesh:claritas$publishedMeshes)
            if(mesh!=null&&mesh.polygonCount>0&&mesh.gpuStatus!=makamys.neodymium.renderer.Mesh.GPUStatus.SENT)return false;
        return true;
    }

    @Inject(method = "updateRenderer", at = @At("HEAD"))
    private void claritas$beginUpdate(CallbackInfo ci) {
        claritas$building = needsUpdate;
        if (claritas$building) {
            claritas$buildingChunk = worldObj.getChunkFromChunkCoords(posX >> 4, posZ >> 4);
            Collections.fill(claritas$meshes, null);
        }
    }

    @Redirect(method = "updateRenderer", at = @At(value = "INVOKE", target = "Lnet/minecraft/src/ChunkCache;extendedLevelsInChunkCache()Z"))
    private boolean claritas$emptySection(ChunkCache cache) {
        if (Neodymium.isActive() && claritas$buildingChunk.getAreLevelsEmpty(posY, posY + 15)) {
            ++LodHooks.emptyRebuildsSkipped;
            bytesDrawn = 0;
            return true;
        }
        if (Neodymium.isActive()) ((LodHooks.LightCache) cache).claritas$cacheLight(posX - 1, posY - 1, posZ - 1);
        return cache.extendedLevelsInChunkCache();
    }

    @Redirect(method = "updateRenderer", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glNewList(II)V", remap = false))
    private void claritas$beginPass(int list, int mode) {
        if (!Neodymium.isActive()) {
            GL11.glNewList(list, mode);
            return;
        }
        int pass = list - glRenderList;
        claritas$capture = nd$beginRenderPass(pass);
        claritas$meshes.set(pass, claritas$capture);
    }

    @Redirect(method = "updateRenderer", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glEndList()V", remap = false))
    private void claritas$endPass() {
        if (!Neodymium.isActive()) GL11.glEndList();
        else nd$endRenderPass(claritas$capture);
        claritas$capture = null;
    }

    @Inject(method = "updateRenderer", at = @At("RETURN"))
    private void claritas$publish(CallbackInfo ci) {
        if (!claritas$building) return;
        claritas$compiledChunk = claritas$buildingChunk;
        claritas$compiledVersion = LodHooks.version(claritas$compiledChunk);
        if (Neodymium.isActive()) {
            Neodymium.renderer.onWorldRendererPost((WorldRenderer) (Object) this, false);
            for(int i=0;i<4;++i)claritas$publishedMeshes[i]=claritas$meshes.get(i);
            Collections.fill(claritas$meshes, null);
        }
        ++LodHooks.terrainRevision;
        LodHooks.clipChanged((WorldRenderer)(Object)this);
        claritas$building = false;
        claritas$buildingChunk = null;
    }

    @Inject(method = "markDirty", at = @At("HEAD"))
    private void claritas$invalidateTerrain(CallbackInfo ci) {
        if (!needsUpdate){++LodHooks.terrainRevision;LodHooks.clipChanged((WorldRenderer)(Object)this);}
    }

    @Inject(method = "setDontDraw", at = @At("HEAD"))
    private void claritas$release(CallbackInfo ci) {
        // Real relocations release the old section before replacing its bounds.
        // The clip cache compares those bounds when the queued section is read.
        LodHooks.clipChanged((WorldRenderer)(Object)this);
        if (Neodymium.isActive()) Neodymium.renderer.onWorldRendererChanged(
                (WorldRenderer) (Object) this, NeoRenderer.WorldRendererChange.DELETED);
        claritas$compiledChunk = null;
        ++LodHooks.terrainRevision;
    }

}

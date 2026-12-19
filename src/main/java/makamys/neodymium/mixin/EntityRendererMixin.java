package makamys.neodymium.mixin;

import makamys.neodymium.lod.*;
import makamys.neodymium.renderer.TeleportTransition;
import net.minecraft.src.*;
import org.objectweb.asm.Opcodes;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.glu.Project;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin implements LodHooks.Lightmap {
    @Shadow @Final private DynamicTexture lightmapTexture;
    @Shadow public float farPlaneDistance;
    @Shadow private Minecraft mc;
    @Shadow private double cameraZoom;

    @Shadow
    private void renderCloudsCheck(RenderGlobal renderGlobal, float partialTick) {
        throw new AssertionError();
    }

    public int claritas$lightmapTexture() { return lightmapTexture.getGlTextureId(); }

    @Inject(method="renderWorld",at=@At("RETURN"))
    private void claritas$presentTeleport(float partialTick,long deadline,CallbackInfo ci) {
        TeleportTransition.draw(mc);
    }

    @Inject(method="getFOVModifier",at=@At("RETURN"),cancellable=true)
    private void claritas$zoomFov(float partialTick,boolean world,CallbackInfoReturnable<Float> cir) {
        if(world)cir.setReturnValue(LodZoom.fov(cir.getReturnValue()));
    }

    @Redirect(method="updateCameraAndRender",at=@At(value="FIELD",target="Lnet/minecraft/src/GameSettings;mouseSensitivity:F",opcode=Opcodes.GETFIELD))
    private float claritas$zoomSensitivity(GameSettings settings) {
        return (float)(((settings.mouseSensitivity*.6+.2)/Math.cbrt(LodZoom.magnification())-.2)/.6);
    }

    @Redirect(method = "setupCameraTransform", at = @At(value = "FIELD", target = "Lnet/minecraft/src/EntityRenderer;farPlaneDistance:F", opcode = Opcodes.PUTFIELD))
    private void claritas$farPlane(EntityRenderer renderer, float vanillaDistance) {
        farPlaneDistance = LodManager.isActive() ? LodSettings.radius() : vanillaDistance;
    }

    @Redirect(method = "setupCameraTransform", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/util/glu/Project;gluPerspective(FFFF)V", remap = false))
    private void claritas$worldPerspective(float fov, float aspect, float near, float far, float partialTick, int pass) {
        Entity view = mc.renderViewEntity;
        if (LodManager.isActive() && view != null && mc.theWorld != null && cameraZoom == 1
                && mc.gameSettings.thirdPersonView == 0 && !mc.gameSettings.debugCamEnable) {
            double previousTickWeight = 1 - partialTick;
            double y = view.posY + (view.lastTickPosY - view.posY) * previousTickWeight;
            // The terrain bound includes headroom above the 256-block build limit.
            double terrainDistance = y - 320;
            if (terrainDistance > 512) {
                double x = view.posX + (view.lastTickPosX - view.posX) * previousTickWeight;
                double z = view.posZ + (view.lastTickPosZ - view.posZ) * previousTickWeight;
                double nearest = claritas$nearestGeometry(view, x, y, z, previousTickWeight, terrainDistance);
                near = LodClipRange.nearForDistantWorld(near, far, fov, aspect, nearest);
            }
        }
        // The world and native section frustum use this projection. The hand has a separate one.
        makamys.neodymium.benchmark.RendererBenchmark.offsetCoverageProjection(mc.displayWidth,mc.displayHeight);
        Project.gluPerspective(fov,aspect,near,far);
    }

    @Unique
    private double claritas$nearestGeometry(Entity view, double x, double y, double z,
            double previousTickWeight, double terrainDistance) {
        double nearest = terrainDistance;
        for (Object object : mc.theWorld.loadedEntityList) {
            Entity entity = (Entity) object;
            if (entity == view) continue;
            AxisAlignedBB box = entity.getVisualBoundingBox();
            if (box == null) box = entity.boundingBox;
            double dy = claritas$axisGap(y, box.minY, box.maxY, (entity.lastTickPosY - entity.posY) * previousTickWeight);
            if (dy >= nearest) continue;
            double dx = claritas$axisGap(x, box.minX, box.maxX, (entity.lastTickPosX - entity.posX) * previousTickWeight);
            double dz = claritas$axisGap(z, box.minZ, box.maxZ, (entity.lastTickPosZ - entity.posZ) * previousTickWeight);
            nearest = Math.min(nearest, Math.sqrt(dx * dx + dy * dy + dz * dz));
            if (nearest <= 32) break;
        }
        return nearest;
    }

    @Unique
    private static double claritas$axisGap(double eye, double min, double max, double movement) {
        return Math.max(0, Math.max(min + Math.min(0, movement) - eye, eye - max - Math.max(0, movement)));
    }

    @Redirect(method = "renderWorld", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/src/EntityRenderer;renderCloudsCheck(Lnet/minecraft/src/RenderGlobal;F)V", ordinal = 0))
    private void claritas$deferClouds(EntityRenderer renderer, RenderGlobal renderGlobal, float partialTick) {
        if (!LodManager.isActive())
            renderCloudsCheck(renderGlobal, partialTick);
    }

    @Inject(method = "renderWorld", at = @At(value = "INVOKE", shift = At.Shift.AFTER, ordinal = 1,
            target = "Lnet/minecraft/src/RenderGlobal;sortAndRender(Lnet/minecraft/src/EntityLivingBase;ID)I"))
    private void claritas$cloudsAfterTerrain(float partialTick, long deadline, CallbackInfo ci) {
        if (!LodManager.isActive() || mc.renderViewEntity.posY >= 128.0 || !mc.gameSettings.shouldRenderClouds())
            return;
        // The LOD pass clears depth and then resolves it to the native projection.
        // Draw the early clouds against that resolved depth and before translucent terrain.
        GL11.glPushAttrib(GL11.GL_FOG_BIT | GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_TEXTURE_BIT);
        try {
            renderCloudsCheck(mc.renderGlobal, partialTick);
        } finally {
            GL11.glPopAttrib();
        }
    }
}

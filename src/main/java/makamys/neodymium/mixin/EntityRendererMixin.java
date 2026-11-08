package makamys.neodymium.mixin;

import makamys.neodymium.lod.*;
import net.minecraft.src.*;
import org.objectweb.asm.Opcodes;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin implements LodHooks.Lightmap {
    @Shadow @Final private DynamicTexture lightmapTexture;
    @Shadow public float farPlaneDistance;
    @Shadow private Minecraft mc;

    @Shadow
    private void renderCloudsCheck(RenderGlobal renderGlobal, float partialTick) {
        throw new AssertionError();
    }

    public int claritas$lightmapTexture() { return lightmapTexture.getGlTextureId(); }

    @Redirect(method = "setupCameraTransform", at = @At(value = "FIELD", target = "Lnet/minecraft/src/EntityRenderer;farPlaneDistance:F", opcode = Opcodes.PUTFIELD))
    private void claritas$farPlane(EntityRenderer renderer, float vanillaDistance) {
        farPlaneDistance = LodManager.isActive() ? LodSettings.radius() : vanillaDistance;
    }

    @Inject(method = "setupFog", at = @At("RETURN"))
    private void claritas$fog(int type, float partialTick, CallbackInfo ci) {
        LodManager.adjustFog(type, farPlaneDistance);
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

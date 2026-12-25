package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodManager;
import makamys.neodymium.config.Config;
import net.minecraft.src.EntityRenderer;
import net.minecraft.src.Minecraft;
import net.minecraft.src.Potion;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Applies the load frontier only to ordinary overworld distance fog. */
@Mixin(EntityRenderer.class)
public class EntityRendererLodMixin {
    @Shadow public float farPlaneDistance;
    @Shadow private Minecraft mc;
    @Unique private int claritas$fogMode;
    @Unique private float claritas$fogEnd;

    @Inject(method="renderWorld",at=@At("RETURN"))
    private void claritas$detailLegend(float partialTick,long deadline,CallbackInfo ci){
        LodManager.drawDetailLegend(mc);
    }

    @Inject(method="setupFog",at=@At("HEAD"))
    private void claritas$beginFog(int type,float partialTick,CallbackInfo ci){
        claritas$fogMode=0;
        claritas$fogEnd=Float.NaN;
    }

    @Redirect(method="setupFog",at=@At(value="INVOKE",target="Lorg/lwjgl/opengl/GL11;glFogi(II)V",remap=false))
    private void claritas$setFogMode(int name,int value){
        GL11.glFogi(name,value);
        if(name==GL11.GL_FOG_MODE)claritas$fogMode=value;
    }

    @Redirect(method="setupFog",at=@At(value="INVOKE",target="Lorg/lwjgl/opengl/GL11;glFogf(IF)V",remap=false))
    private void claritas$setFogDistance(int name,float value){
        GL11.glFogf(name,value);
        if(name==GL11.GL_FOG_END)claritas$fogEnd=value;
    }

    @Inject(method = "setupFog", at = @At("RETURN"))
    private void claritas$applyFog(int type,float partialTick,CallbackInfo ci){
        if(Config.lodLoadingFog&&type>=0&&type!=999&&claritas$fogMode==GL11.GL_LINEAR
                &&claritas$fogEnd>=farPlaneDistance&&!mc.renderViewEntity.isPotionActive(Potion.blindness))
            LodManager.applyLoadingFog(farPlaneDistance);
    }
}

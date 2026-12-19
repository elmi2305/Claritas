package makamys.neodymium.mixin.lod;

import makamys.neodymium.renderer.WorldCurvature;
import makamys.neodymium.lod.LodManager;
import net.minecraft.src.RenderManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/** Keep entity render origins on the same curved surface as terrain. */
@Mixin(RenderManager.class)
public abstract class EntityCurvatureMixin {
    @Unique private final WorldCurvature.Position claritas$curvedPosition=new WorldCurvature.Position();

    @ModifyArgs(method="renderEntityWithPosYaw", at=@At(value="INVOKE",
            target="Lnet/minecraft/src/Render;doRender(Lnet/minecraft/src/Entity;DDDFF)V"))
    private void claritas$curveEntityOrigin(Args args) {
        if(!LodManager.isActive())return;
        float radius=WorldCurvature.radiusAtEye(RenderManager.renderPosY);
        if(radius<=0)return;
        WorldCurvature.curveRelative(claritas$curvedPosition,args.get(1),args.get(2),args.get(3),radius,
                WorldCurvature.surfaceRadius(radius,RenderManager.renderPosY));
        args.set(1,claritas$curvedPosition.x);args.set(2,claritas$curvedPosition.y);args.set(3,claritas$curvedPosition.z);
    }

    @ModifyArgs(method="renderEntityWithPosYaw", at=@At(value="INVOKE",
            target="Lnet/minecraft/src/Render;doRenderShadowAndFire(Lnet/minecraft/src/Entity;DDDFF)V"))
    private void claritas$curveEntityShadow(Args args) {
        if(!LodManager.isActive())return;
        float radius=WorldCurvature.radiusAtEye(RenderManager.renderPosY);
        if(radius<=0)return;
        WorldCurvature.curveRelative(claritas$curvedPosition,args.get(1),args.get(2),args.get(3),radius,
                WorldCurvature.surfaceRadius(radius,RenderManager.renderPosY));
        args.set(1,claritas$curvedPosition.x);args.set(2,claritas$curvedPosition.y);args.set(3,claritas$curvedPosition.z);
    }

}

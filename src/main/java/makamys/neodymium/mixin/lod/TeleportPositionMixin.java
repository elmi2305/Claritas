package makamys.neodymium.mixin.lod;

import makamys.neodymium.mixin.NetClientHandlerAccessor;
import makamys.neodymium.renderer.TeleportTransition;
import net.minecraft.src.Minecraft;
import net.minecraft.src.NetClientHandler;
import net.minecraft.src.Packet10Flying;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(NetClientHandler.class)
public abstract class TeleportPositionMixin {
    @Unique private boolean claritas$largePositionChange;

    @Inject(method = "handleFlying", at = @At("HEAD"))
    private void claritas$detectJump(Packet10Flying packet, CallbackInfo ci) {
        Minecraft mc = Minecraft.getMinecraft();
        var player = mc.thePlayer;
        claritas$largePositionChange = player != null && packet.moving
                && ((NetClientHandlerAccessor)this).isDoneLoadingTerrain()
                && Math.max(Math.abs(packet.yPosition - player.posY),
                        Math.max(Math.abs(packet.xPosition - player.posX), Math.abs(packet.zPosition - player.posZ))) >= 1024;
    }

    @Inject(method = "handleFlying", at = @At("RETURN"))
    private void claritas$snapJump(Packet10Flying packet, CallbackInfo ci) {
        Minecraft mc = Minecraft.getMinecraft();
        if (claritas$largePositionChange && mc.thePlayer != null) TeleportTransition.begin(mc,mc.thePlayer);
    }
}

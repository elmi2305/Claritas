package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodZoom;
import makamys.neodymium.lod.LodLoading;
import makamys.neodymium.lod.LodManager;
import net.minecraft.src.InventoryPlayer;
import net.minecraft.src.Minecraft;
import org.lwjgl.input.Keyboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class ZoomMixin {
    @Unique private long claritas$frameStart;
    @Shadow private int getLimitFramerate(){throw new AssertionError();}

    @Inject(method="runTick",at=@At(value="INVOKE",target="Lnet/minecraft/src/KeyBinding;setKeyBindState(IZ)V"))
    private void claritas$debugKeys(CallbackInfo ci){
        LodLoading.keyEvent((Minecraft)(Object)this,Keyboard.getEventKey(),Keyboard.getEventKeyState());
    }
    @Inject(method="runGameLoop",at=@At("HEAD"))
    private void claritas$zoom(CallbackInfo ci){
        claritas$frameStart=System.nanoTime();
        Minecraft mc=(Minecraft)(Object)this;
        LodManager.beginClientFrame();
        LodZoom.update(mc);
        LodLoading.keyboard(mc);
    }

    @Redirect(method="runGameLoop",at=@At(value="INVOKE",target="Lnet/minecraft/src/Minecraft;getLimitFramerate()I",ordinal=0))
    private int claritas$paceSpeedup(Minecraft mc){
        if(!LodLoading.pacesGame(mc))return getLimitFramerate();
        LodLoading.paceFrame(claritas$frameStart);
        return 0;
    }

    @Redirect(method="runTick",at=@At(value="INVOKE",target="Lnet/minecraft/src/InventoryPlayer;changeCurrentItem(I)V"))
    private void claritas$zoomWheel(InventoryPlayer inventory,int delta){
        if(LodZoom.held((Minecraft)(Object)this))LodZoom.scroll(delta);
        else inventory.changeCurrentItem(delta);
    }
}

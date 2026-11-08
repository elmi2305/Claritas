package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.GuiLodSettings;
import net.minecraft.src.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiVideoSettings.class)
public abstract class VideoSettingsMixin extends GuiScreen {
    @Inject(method = "initGui", at = @At("RETURN"))
    private void claritas$lodButton(CallbackInfo ci) {
        buttonList.removeIf(entry -> entry instanceof GuiButton button && button.id == 200);
        int y = height / 6 + 178;
        buttonList.add(new GuiButton(200, width / 2 - 155, y, 150, 20, I18n.getString("gui.done")));
        buttonList.add(new GuiButton(201, width / 2 + 5, y, 150, 20, "LOD Settings..."));
    }

    @Inject(method = "actionPerformed", at = @At("HEAD"), cancellable = true)
    private void claritas$openLod(GuiButton button, CallbackInfo ci) {
        if (button.enabled && button.id == 201) {
            mc.displayGuiScreen(new GuiLodSettings(this));
            ci.cancel();
        }
    }
}

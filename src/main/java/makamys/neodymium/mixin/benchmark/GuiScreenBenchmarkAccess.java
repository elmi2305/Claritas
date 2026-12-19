package makamys.neodymium.mixin.benchmark;

import net.minecraft.src.GuiButton;
import net.minecraft.src.GuiScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(GuiScreen.class)
public interface GuiScreenBenchmarkAccess {
    @Invoker("actionPerformed")
    void claritas$click(GuiButton button);
}

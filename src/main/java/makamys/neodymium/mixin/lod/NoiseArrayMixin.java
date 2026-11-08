package makamys.neodymium.mixin.lod;

import net.minecraft.src.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(NoiseGeneratorOctaves.class)
public abstract class NoiseArrayMixin {
    @ModifyVariable(method = "generateNoiseOctaves([DIIIIIIDDD)[D", at = @At("HEAD"), argsOnly = true)
    private double[] claritas$resize(double[] input, double[] unused, int x, int y, int z, int width, int height, int depth) {
        return input != null && input.length < width * height * depth ? null : input;
    }
}

package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodHooks;
import net.minecraft.src.ClippingHelper;
import net.minecraft.src.Frustrum;
import org.spongepowered.asm.mixin.*;

@Mixin(Frustrum.class)
public abstract class FrustumMixin implements LodHooks.Frustum {
    @Shadow private ClippingHelper clippingHelper;
    @Shadow private double xPosition, yPosition, zPosition;

    public boolean claritas$snapshot(double[] previous) {
        boolean changed = previous[0] != xPosition || previous[1] != yPosition || previous[2] != zPosition;
        previous[0] = xPosition;
        previous[1] = yPosition;
        previous[2] = zPosition;
        for (int i = 0; i < 24; ++i) {
            double value = clippingHelper.frustum[i / 4][i % 4];
            changed |= previous[i + 3] != value;
            previous[i + 3] = value;
        }
        return changed;
    }
}

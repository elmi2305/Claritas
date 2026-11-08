package makamys.neodymium.mixin.lod;

import net.minecraft.src.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(ClippingHelper.class)
public abstract class ClippingHelperMixin {
    @Shadow public float[][] frustum;

    /** Conservative positive-vertex frustum test. */
    @Overwrite
    public boolean isBoxInFrustum(double par1, double par3, double par5, double par7, double par9, double par11)
    {
        for (int i = 0; i < 6; ++i)
        {
            float[] plane = this.frustum[i];
            double x = plane[0] >= 0 ? par7 : par1;
            double y = plane[1] >= 0 ? par9 : par3;
            double z = plane[2] >= 0 ? par11 : par5;
            if (plane[0] * x + plane[1] * y + plane[2] * z + plane[3] <= 0.0D)
                return false;
        }

        return true;
    }
}

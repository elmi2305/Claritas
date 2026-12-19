package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodHooks;
import makamys.neodymium.renderer.WorldCurvature;
import net.minecraft.src.AxisAlignedBB;
import net.minecraft.src.ClippingHelper;
import net.minecraft.src.Frustrum;
import org.spongepowered.asm.mixin.*;

@Mixin(Frustrum.class)
public abstract class FrustumMixin implements LodHooks.Frustum {
    @Shadow private ClippingHelper clippingHelper;
    @Shadow private double xPosition, yPosition, zPosition;
    @Unique private final WorldCurvature.Bounds claritas$curved = new WorldCurvature.Bounds();

    @Override
    public boolean claritas$curvedSectionVisible(AxisAlignedBB box,double eyeHeight) {
        double eyeY=yPosition+eyeHeight;
        float radius=WorldCurvature.radiusAtEye(eyeY);
        if(radius<=0) return ((Frustrum)(Object)this).isBoundingBoxInFrustum(box);
        claritas$curved.set(box.minX-xPosition,box.minY-eyeY-.25,box.minZ-zPosition,
                box.maxX-xPosition,box.maxY-eyeY+.25,box.maxZ-zPosition,radius,WorldCurvature.surfaceRadius(radius,eyeY));
        return clippingHelper.isBoxInFrustum(
                claritas$curved.minX,claritas$curved.minY+eyeHeight,claritas$curved.minZ,
                claritas$curved.maxX,claritas$curved.maxY+eyeHeight,claritas$curved.maxZ);
    }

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

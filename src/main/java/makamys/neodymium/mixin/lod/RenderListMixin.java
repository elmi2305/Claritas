package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodHooks;
import net.minecraft.src.RenderList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(RenderList.class)
public class RenderListMixin implements LodHooks.DisplayList {
    @Shadow private double field_78425_d, field_78426_e, field_78423_f;

    @Override
    public void claritas$setCamera(double x, double y, double z) {
        field_78425_d = x;
        field_78426_e = y;
        field_78423_f = z;
    }
}

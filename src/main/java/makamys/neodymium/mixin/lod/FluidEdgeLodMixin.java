package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodFluidEdge;
import net.minecraft.src.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/** Hide missing-data side walls without allocating a cancellable callback per water-face query. */
@Mixin(BlockFluid.class)
public class FluidEdgeLodMixin {
    @Redirect(method="shouldSideBeRendered",at=@At(value="INVOKE",
            target="Lnet/minecraft/src/IBlockAccess;getBlockMaterial(III)Lnet/minecraft/src/Material;"))
    private Material claritas$edgeMaterial(IBlockAccess access,int x,int y,int z,
            IBlockAccess original,int originalX,int originalY,int originalZ,int side){
        // The original water/lava method hides a face against its own material.
        // This also preserves lava's early-return path and its rendered-side flag.
        return LodFluidEdge.material(access,x,y,z,side,((Block)(Object)this).blockMaterial);
    }
}

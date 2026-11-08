package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodManager;
import net.minecraft.src.BlockFluid;
import net.minecraft.src.IBlockAccess;
import net.minecraft.src.Material;
import net.minecraft.src.RenderBlocks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(RenderBlocks.class)
public class FluidHeightMixin {
    @Shadow public IBlockAccess blockAccess;

    /**
     * @author Claritas contributors
     * @reason Keep the native water surface level across the LOD boundary.
     */
    @Overwrite
    private float getFluidHeight(int x, int y, int z, Material material) {
        int samples = 0;
        float height = 0;
        for (int corner = 0; corner < 4; corner++) {
            int sampleX = x - (corner & 1);
            int sampleZ = z - (corner >> 1 & 1);
            if (blockAccess.getBlockMaterial(sampleX, y + 1, sampleZ) == material) return 1;
            Material sample = blockAccess.getBlockMaterial(sampleX, y, sampleZ);
            if (sample == material) {
                int metadata = blockAccess.getBlockMetadata(sampleX, y, sampleZ);
                float sampleHeight = BlockFluid.getFluidHeightPercent(metadata);
                if (metadata >= 8 || metadata == 0) {
                    height += sampleHeight * 10;
                    samples += 10;
                }
                height += sampleHeight;
                samples++;
            } else if (!sample.isSolid() && !(material == Material.water && LodManager.isActive()
                    && LodManager.isChunkWithoutData(blockAccess, sampleX, sampleZ))) {
                height++;
                samples++;
            }
        }
        return 1 - height / samples;
    }
}

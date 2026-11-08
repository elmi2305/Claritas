package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodHooks;
import net.minecraft.src.*;
import org.spongepowered.asm.mixin.*;

@Mixin(ChunkCache.class)
public abstract class ChunkLightCacheMixin implements LodHooks.LightCache {
    @Shadow public abstract int getSkyBlockTypeBrightness(EnumSkyBlock light, int x, int y, int z);
    @Unique private short[] renderLightCache;
    @Unique private boolean renderLightCacheEnabled;
    @Unique private int lightBaseX, lightBaseY, lightBaseZ;

    /** Only enable on the short-lived cache owned by a single terrain mesh rebuild. */
    public void claritas$cacheLight(int x, int y, int z)
    {
        lightBaseX = x; lightBaseY = y; lightBaseZ = z;
        renderLightCacheEnabled = true;
        renderLightCache = null;
    }

    /** Cache the unmixed per-section light while retaining each caller minimum. */
    @Overwrite
    public int getLightBrightnessForSkyBlocks(int par1, int par2, int par3, int par4)
    {
        int index = -1;
        if (renderLightCacheEnabled) {
            int x = par1 - lightBaseX, y = par2 - lightBaseY, z = par3 - lightBaseZ;
            if ((x | y | z) >= 0 && x < 18 && y < 18 && z < 18) {
                if (renderLightCache == null) {
                    renderLightCache = new short[18 * 18 * 18];
                    java.util.Arrays.fill(renderLightCache, (short)-1);
                }
                index = (y * 18 + z) * 18 + x;
                int cached = renderLightCache[index];
                if (cached != -1)
                    return (cached & 0xF0) << 16 | Math.max(cached & 15, par4) << 4;
            }
        }
        int var5 = this.getSkyBlockTypeBrightness(EnumSkyBlock.Sky, par1, par2, par3);
        int var6 = this.getSkyBlockTypeBrightness(EnumSkyBlock.Block, par1, par2, par3);

        // Cache the unmixed light. Each caller's emissive minimum remains independent.
        if (index >= 0) renderLightCache[index] = (short)(var5 << 4 | var6);

        if (var6 < par4)
        {
            var6 = par4;
        }

        return var5 << 20 | var6 << 4;
    }
}

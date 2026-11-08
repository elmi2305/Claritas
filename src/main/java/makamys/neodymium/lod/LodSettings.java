package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import net.minecraft.src.Minecraft;
import net.minecraft.src.World;
import net.minecraft.src.WorldType;

public final class LodSettings {
    public static final int MAX_RADIUS = 16384;
    private LodSettings() {}

    public static int radius() { return Config.lodDistance * 16; }

    public static boolean supports(World world) {
        if (!Config.lodEnabled || world == null || world.provider.dimensionId != 0) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (!mc.isSingleplayer() || mc.gameSettings.renderDistance != 0) return false;
        WorldType type = world.getWorldInfo().getTerrainType();
        return type == WorldType.DEFAULT || type == WorldType.LARGE_BIOMES || type == WorldType.FLAT;
    }

    public static void apply(int distance, int quality) {
        Config.setLodSettings(distance / 16, quality);
        LodManager.onSettingsChanged();
    }
}

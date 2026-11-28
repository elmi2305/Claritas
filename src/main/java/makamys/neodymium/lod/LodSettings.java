package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import net.minecraft.src.Minecraft;
import net.minecraft.src.World;
import net.minecraft.src.WorldType;

public final class LodSettings {
    public static final int MAX_RADIUS = 262144;
    private static final int[] DISTANCES = {256,512,1024,2048,4096,8192,16384,32768,65536,131072,MAX_RADIUS};
    private LodSettings() {}

    public static int radius() { return Config.lodDistance * 16; }

    public static int[] distances() { return DISTANCES.clone(); }

    public static int clampSatelliteDetail(int detail) {
        return detail <= 0 ? 0 : Math.max(LodOverviewDetail.AUTO_DETAIL, Math.min(512, detail));
    }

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

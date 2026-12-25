package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import net.minecraft.src.Minecraft;
import net.minecraft.src.World;
import net.minecraft.src.WorldType;

public final class LodSettings {
    public static final int MAX_RADIUS = 262144;
    public static final int MAX_QUALIFICATION_RADIUS = 1_048_576;
    public static final int FULL_WORLD = LodWorldBounds.DIAGONAL;
    private static final int[] DISTANCES = {256,512,1024,2048,4096,8192,16384,32768,65536,131072,MAX_RADIUS,FULL_WORLD};
    private LodSettings() {}

    public static int radius() { return Config.lodDistance * 16; }
    public static boolean fullWorld() { return radius() == FULL_WORLD; }

    public static int clampDistanceChunks(int chunks, boolean qualification) {
        if(chunks==FULL_WORLD/16)return chunks;
        return Math.max(16,Math.min((qualification?MAX_QUALIFICATION_RADIUS:MAX_RADIUS)/16,chunks));
    }

    public static int[] distances() { return DISTANCES.clone(); }

    public static int clampSatelliteDetail(int detail) {
        for(int preset:LodOverviewDetail.PRESETS)if(detail<=preset)return preset;
        return 512;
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

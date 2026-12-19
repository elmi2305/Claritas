package makamys.neodymium.benchmark;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import makamys.neodymium.Neodymium;
import makamys.neodymium.item.TeleportWand;
import net.minecraft.server.MinecraftServer;
import net.minecraft.src.EntityPlayerMP;
import net.minecraft.src.IntegratedServer;
import net.minecraft.src.Minecraft;
import net.minecraft.src.WorldServer;

/** Benchmark access to addon state without modifying the game dependency. */
public final class BenchmarkHooks {
    private static volatile CameraJump cameraJump;
    static double lastCameraJumpAckMillis;
    private static volatile LandmarkEdit landmarkEdit;
    private static final List<net.minecraft.src.Entity> validationEntities = new ArrayList<>();
    private static boolean validationEntitiesSpawned;

    private static final int SLAB_X = 29_999_984, SLAB_Z = 48, SLAB_TOP = 223, DIAMOND_BLOCK = 57;

    private static final class LandmarkEdit {
        final IntegratedServer server;
        volatile boolean applied;
        volatile String failure;

        LandmarkEdit(IntegratedServer server) { this.server = server; }
    }

    private static final class CameraJump {
        final IntegratedServer server;
        final String username;
        final double x, y, z;
        final float yaw, pitch;
        final long requestedAt = System.nanoTime();
        boolean sent;

        CameraJump(IntegratedServer server, String username, double x, double y, double z, float yaw, float pitch) {
            this.server = server;
            this.username = username;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    /** Keep the client at the current position until a large jump arrives from the server. */
    static boolean placeCamera(Minecraft mc, double x, double y, double z, float yaw, float pitch) {
        IntegratedServer server = mc.getIntegratedServer();
        CameraJump jump = cameraJump;
        if (jump != null && jump.server == server) {
            if (Math.abs(jump.x - mc.thePlayer.posX) >= 1 || Math.abs(jump.z - mc.thePlayer.posZ) >= 1) {
                if (System.nanoTime() - jump.requestedAt > 30_000_000_000L)
                    throw new IllegalStateException("Integrated server did not acknowledge benchmark teleport");
                return false;
            }
        }
        if (jump != null) {
            lastCameraJumpAckMillis = (System.nanoTime() - jump.requestedAt) / 1e6;
            cameraJump = null;
        }
        if (server != null && Math.max(Math.abs(x - mc.thePlayer.posX), Math.abs(z - mc.thePlayer.posZ)) >= 64) {
            // A client movement packet sweeps collisions across the whole displacement.
            cameraJump = new CameraJump(server, mc.thePlayer.username, x, y, z, yaw, pitch);
            return false;
        }
        mc.thePlayer.setPositionAndRotation(x, y, z, yaw, pitch);
        return true;
    }

    static boolean cameraJumpPending() {
        return cameraJump != null;
    }

    /** Send the game's normal position packet from the integrated server thread. */
    public static void applyCameraJump(MinecraftServer server) {
        WandInputRoute.serverTick(server);
        applyLandmarkEdit(server);
        CameraJump jump = cameraJump;
        if (jump == null || jump.server != server || jump.sent) return;
        for (Object entry : server.getConfigurationManager().playerEntityList) {
            if (entry instanceof EntityPlayerMP player && jump.username.equals(player.username)) {
                jump.sent = true;
                if (Boolean.getBoolean("neodymium.benchmark.stageLongJumps")) {
                    TeleportWand.placeWithStagedChunks(player, jump.x, jump.y, jump.z, jump.yaw, jump.pitch);
                } else {
                    player.playerNetServerHandler.setPlayerLocation(jump.x, jump.y, jump.z, jump.yaw, jump.pitch);
                }
                return;
            }
        }
    }

    /** Exercise the normal server and client block-update path in the marked test fixture. */
    static boolean landmarkEditObserved(Minecraft mc) {
        LandmarkEdit edit = landmarkEdit;
        if (edit == null) {
            IntegratedServer server = mc.getIntegratedServer();
            if (server == null || !"LOD-RENDER-BENCH".equals(server.getFolderName())
                    || mc.theWorld.getBlockId(SLAB_X, SLAB_TOP, SLAB_Z) != DIAMOND_BLOCK) return false;
            landmarkEdit = new LandmarkEdit(server);
            return false;
        }
        if (edit.failure != null) throw new IllegalStateException(edit.failure);
        if (!edit.applied) return false;
        for (int x = SLAB_X; x < SLAB_X + 16; ++x) {
            for (int z = SLAB_Z; z < SLAB_Z + 16; ++z) {
                if (mc.theWorld.getBlockId(x, SLAB_TOP, z) != 0
                        || mc.theWorld.getBlockId(x, SLAB_TOP - 1, z) != DIAMOND_BLOCK) return false;
            }
        }
        return true;
    }

    private static void applyLandmarkEdit(MinecraftServer server) {
        LandmarkEdit edit = landmarkEdit;
        if (edit == null || edit.server != server || edit.applied || edit.failure != null) return;
        WorldServer world = server.worldServerForDimension(0);
        if (world == null || !world.theChunkProviderServer.chunkExists(SLAB_X >> 4, SLAB_Z >> 4)) return;
        for (int x = SLAB_X; x < SLAB_X + 16; ++x) {
            for (int z = SLAB_Z; z < SLAB_Z + 16; ++z) {
                if (world.getBlockId(x, SLAB_TOP, z) != DIAMOND_BLOCK
                        || world.getBlockId(x, SLAB_TOP - 1, z) != DIAMOND_BLOCK) {
                    edit.failure = "The benchmark slab does not match the disposable edge fixture";
                    return;
                }
            }
        }
        for (int x = SLAB_X; x < SLAB_X + 16; ++x) {
            for (int z = SLAB_Z; z < SLAB_Z + 16; ++z) world.setBlock(x, SLAB_TOP, z, 0, 0, 3);
        }
        edit.applied = true;
    }

    public interface RenderView {
        int claritas$pendingRebuilds();
        Map<String, Object> claritas$rendererStatistics();
        Map<String, Object> claritas$entityRenderCounts();
    }

    public static int pendingRebuilds(Minecraft mc) {
        return ((RenderView)mc.renderGlobal).claritas$pendingRebuilds();
    }

    public static Map<String, Object> rendererStatistics(Minecraft mc) {
        return ((RenderView)mc.renderGlobal).claritas$rendererStatistics();
    }

    public static Map<String, Object> entityRenderCounts(Minecraft mc) {
        return ((RenderView)mc.renderGlobal).claritas$entityRenderCounts();
    }

    /** Read the client entity list and zoom range decisions without spawning or loading anything. */
    public static Map<String, Object> observedEntities(Minecraft mc) {
        Map<String,Object> result=new LinkedHashMap<>();
        if(mc.theWorld==null||mc.thePlayer==null){result.put("available",false);return result;}
        List<Map<String,Object>> distant=new ArrayList<>();
        int remote=0,rangeAccepted=0;
        for(Object object:mc.theWorld.getLoadedEntityList()) {
            if(!(object instanceof net.minecraft.src.Entity entity)||entity==mc.thePlayer)continue;
            double dx=entity.posX-mc.thePlayer.posX,dy=entity.posY-mc.thePlayer.posY,dz=entity.posZ-mc.thePlayer.posZ;
            double distanceSquared=dx*dx+dy*dy+dz*dz;
            if(distanceSquared<256.0*256.0)continue;
            ++remote;
            boolean accepted=entity.isInRangeToRenderDist(distanceSquared);
            if(accepted)++rangeAccepted;
            if(distant.size()<24){
                Map<String,Object> entry=new LinkedHashMap<>();
                entry.put("type",entity.getClass().getSimpleName());entry.put("entityId",entity.entityId);
                entry.put("position",java.util.Arrays.asList(entity.posX,entity.posY,entity.posZ));
                entry.put("distanceBlocks",Math.sqrt(distanceSquared));entry.put("acceptedByEntityRange",accepted);
                distant.add(entry);
            }
        }
        result.put("available",true);result.put("loadedEntityCount",mc.theWorld.getLoadedEntityList().size());
        result.put("remoteEntityThresholdBlocks",256);result.put("remoteLoadedEntityCount",remote);
        result.put("remoteEntitiesAcceptedByRange",rangeAccepted);result.put("remoteEntities",distant);
        result.put("renderCounts",entityRenderCounts(mc));
        return result;
    }

    /** Add disposable benchmark entities, optionally through the integrated server for saved-NBT tests. */
    public static Map<String, Object> spawnValidationEntities(Minecraft mc, double cameraX, double cameraZ,
            double distantOffset, float cameraYaw, boolean persistOnServer) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (validationEntitiesSpawned) {
            result.put("spawned", false);
            result.put("reason", "already-spawned");
            return result;
        }
        if (mc.getIntegratedServer() == null || !"LOD-RENDER-BENCH".equals(mc.getIntegratedServer().getFolderName())) {
            result.put("spawned", false);
            result.put("reason", "not-the-disposable-benchmark-world");
            return result;
        }

        IntegratedServer server=mc.getIntegratedServer();
        if(persistOnServer && (server==null || server.worldServers.length==0)) {
            result.put("spawned",false);
            result.put("reason",server==null?"no-integrated-server":"no-server-world");
            return result;
        }
        net.minecraft.src.World entityWorld=persistOnServer?server.worldServers[0]:mc.theWorld;
        int centerX = (int)Math.floor(cameraX), centerZ = (int)Math.floor(cameraZ);
        int[] offsets = {-32, 0, 32};
        List<Map<String, Object>> placed = new ArrayList<>();
        boolean allSpawned = true;
        for (int index = 0; index < offsets.length; index++) {
            double angle = Math.toRadians(cameraYaw);
            int x = (int)Math.floor(cameraX - Math.sin(angle) * distantOffset);
            int z = (int)Math.floor(cameraZ + Math.cos(angle) * distantOffset + offsets[index]);
            String type = index == 0 ? "WindMill" : index == 1 ? "Pig" : "fcWindMillVertical";
            if (persistOnServer) entityWorld.getChunkFromBlockCoords(x,z);
            if (!entityWorld.blockExists(x, 0, z)) {
                allSpawned = false;
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("type", type); entry.put("loadedChunk", false);
                placed.add(entry);
                continue;
            }
            // ChunkProviderClient.chunkExists is always true, including its EmptyChunk.
            // A deliberately injected test entity is not evidence of remote terrain streaming.
            boolean resident=!entityWorld.getChunkFromChunkCoords(x>>4,z>>4).isEmpty();
            double ground = entityWorld.getHeightValue(x, z);
            net.minecraft.src.Entity entity;
            if (index == 0) {
                entity = new btw.entity.mechanical.source.WindMillEntity(entityWorld, x + .5, ground + 6.4, z + .5, true);
            } else if (index == 1) {
                net.minecraft.src.EntityPig pig = new net.minecraft.src.EntityPig(entityWorld);
                pig.setPosition(x + .5, ground, z + .5);
                entity = pig;
            } else {
                entity = new btw.entity.mechanical.source.VerticalWindMillEntity(entityWorld, x + .5, ground + 3.4, z + .5);
            }
            if (distantOffset > 0) {
                double targetX = cameraX - Math.sin(angle) * distantOffset;
                double targetZ = cameraZ + Math.cos(angle) * distantOffset + offsets[index];
                double targetY = (persistOnServer ? ground : 63.0) + (index == 0 ? 6.4 : index == 1 ? 0.9 : 3.4);
                entity.setLocationAndAngles(targetX, targetY, targetZ, cameraYaw, 0);
            }
            boolean spawned = entityWorld.spawnEntityInWorld(entity);
            allSpawned &= spawned;
            if (spawned && !persistOnServer) validationEntities.add(entity);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type", type); entry.put("loadedChunk", resident); entry.put("spawned", spawned);
            entry.put("syntheticClientEntity",!persistOnServer);
            entry.put("entityId", entity.entityId); entry.put("position", java.util.Arrays.asList(entity.posX, entity.posY, entity.posZ));
            placed.add(entry);
        }
        validationEntitiesSpawned = true;
        result.put("spawned", allSpawned); result.put("entities", placed);
        result.put("requestedDistantOffsetBlocks", distantOffset);
        return result;
    }

    public static List<Map<String, Object>> validationEntityRanges(Minecraft mc) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (net.minecraft.src.Entity entity : validationEntities) {
            double dx = entity.posX - mc.renderViewEntity.posX;
            double dy = entity.posY - mc.renderViewEntity.posY;
            double dz = entity.posZ - mc.renderViewEntity.posZ;
            double distanceSquared = dx * dx + dy * dy + dz * dz;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type", entity.getClass().getSimpleName()); entry.put("entityId", entity.entityId);
            entry.put("distanceBlocks", Math.sqrt(distanceSquared));
            float baseFov = 70.0f + mc.gameSettings.fovSetting * 40.0f;
            double focalPixels = mc.displayHeight / (2.0 * Math.tan(Math.toRadians(baseFov) * 0.5));
            var visual=entity.getVisualBoundingBox();
            double edge = (visual!=null?visual:entity.boundingBox).getAverageEdgeLength() * entity.renderDistanceWeight;
            entry.put("projectedSizePixels", edge * makamys.neodymium.lod.LodZoom.magnification() * focalPixels / Math.sqrt(distanceSquared));
            entry.put("acceptedByEntityRange", entity.isInRangeToRenderDist(distanceSquared));
            entry.put("stillLoaded", mc.theWorld.getLoadedEntityList().contains(entity));
            result.add(entry);
        }
        return result;
    }

    /** Only client-side entities created by this diagnostic enter this list. */
    static void removeValidationEntities(Minecraft mc){
        for(net.minecraft.src.Entity entity:validationEntities)mc.theWorld.removeEntity(entity);
        validationEntities.clear();
    }

    public static Map<String, Object> backend() {
        if (Neodymium.isActive()) return Neodymium.renderer.statistics();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("backend", "legacy");
        result.put("initialized", false);
        return result;
    }

    public static Map<String,Object> audioStatistics(Minecraft mc){
        return mc.sndManager instanceof makamys.neodymium.sound.SoundCommandBridge.Access access
                ?access.claritas$soundCommands():Map.of("enabled",false,"policy","uninitialized");
    }

    private BenchmarkHooks() {}
}

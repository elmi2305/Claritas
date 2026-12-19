package makamys.neodymium.item;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import makamys.neodymium.Constants;
import makamys.neodymium.lod.LodManager;
import makamys.neodymium.util.ChatUtil;
import net.minecraft.server.MinecraftServer;
import net.minecraft.src.Block;
import net.minecraft.src.ChatMessageComponent;
import net.minecraft.src.Chunk;
import net.minecraft.src.ChunkCoordinates;
import net.minecraft.src.CreativeTabs;
import net.minecraft.src.EntityPlayer;
import net.minecraft.src.EntityPlayerMP;
import net.minecraft.src.Facing;
import net.minecraft.src.Item;
import net.minecraft.src.ItemStack;
import net.minecraft.src.Material;
import net.minecraft.src.Minecraft;
import net.minecraft.src.MovingObjectPosition;
import net.minecraft.src.StatCollector;
import net.minecraft.src.Vec3;
import net.minecraft.src.WorldClient;
import net.minecraft.src.WorldServer;

/** Integrated-server development tool for inspecting distant terrain. */
public final class TeleportWand extends Item {
    private static final int ITEM_ID = 12047;
    private static final int WORLD_LIMIT = 30_000_000;
    private static final double LONG_JUMP_BLOCKS = 4096;

    private TeleportWand() {
        super(ITEM_ID - 256);
        setTextureName("stick");
        setUnlocalizedName("claritas.teleportWand");
        setCreativeTab(CreativeTabs.tabTools);
        setMaxStackSize(1);
    }

    public static void register() {
        Item existing = itemsList[ITEM_ID];
        if (existing == null) {
            new TeleportWand();
        } else if (!(existing instanceof TeleportWand)) {
            Constants.LOGGER.log(System.Logger.Level.WARNING,
                    "Teleport Wand item ID " + ITEM_ID + " is already in use");
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public void addInformation(ItemStack stack, EntityPlayer player, List lines, boolean advanced) {
        lines.add(StatCollector.translateToLocal("item.claritas.teleportWand.controls"));
    }

    @Override
    public boolean isMultiUsePerClick() {
        return false;
    }

    public static boolean isHeld(Minecraft mc) {
        ItemStack held = mc.thePlayer == null ? null : mc.thePlayer.getHeldItem();
        return held != null && held.getItem() instanceof TeleportWand;
    }

    public static void click(Minecraft mc, boolean returning) {
        if (!mc.thePlayer.capabilities.isCreativeMode) {
            ChatUtil.showChatMessage("Teleport Wand requires creative mode.");
            return;
        }
        if (!(mc.getIntegratedServer() instanceof ServerAccess server)) {
            ChatUtil.showChatMessage("Teleport Wand works in locally hosted worlds.");
            return;
        }

        Target target = null;
        if (!returning) {
            Vec3 eye = mc.thePlayer.getPosition(1.0f);
            Vec3 look = mc.thePlayer.getLookVec();
            MovingObjectPosition block = traceLoadedBlocks(mc.theWorld, eye, look);
            if (block != null) {
                target = new Target(block.blockX, block.blockY, block.blockZ, block.sideHit);
            } else {
                ChunkCoordinates column = LodManager.pickTerrain(mc.theWorld, eye, look);
                if (column != null) target = new Target(column.posX, column.posY, column.posZ, -1);
            }
            if (target == null) {
                ChatUtil.showChatMessage("Teleport Wand found no block in that direction.");
                return;
            }
        }
        server.claritas$wandActions().pending.compareAndSet(null,
                new Request(mc.thePlayer.username, mc.thePlayer.entityId, mc.thePlayer.dimension, target));
    }

    private static MovingObjectPosition traceLoadedBlocks(WorldClient world, Vec3 eye, Vec3 look) {
        double bottom = (0 - eye.yCoord) / look.yCoord;
        double top = (world.getHeight() - eye.yCoord) / look.yCoord;
        double start = Math.max(0, Math.min(bottom, top));
        double end = Math.max(bottom, top);
        if (look.yCoord == 0) {
            if (eye.yCoord < 0 || eye.yCoord >= world.getHeight()) return null;
            start = 0;
            end = Double.POSITIVE_INFINITY;
        }
        end = Math.min(end, Math.min(worldEdge(eye.xCoord, look.xCoord), worldEdge(eye.zCoord, look.zCoord)));

        // Trace one loaded chunk at a time to stay under BTW's per-ray block limit.
        while (start < end) {
            Vec3 from = pointOnRay(eye, look, start + 1.0e-7);
            int chunkX = (int) Math.floor(from.xCoord / 16), chunkZ = (int) Math.floor(from.zCoord / 16);
            if (world.getChunkFromChunkCoords(chunkX, chunkZ).isEmpty()) return null;
            double next = Math.min(end, Math.min(chunkEdge(eye.xCoord, look.xCoord, chunkX),
                    chunkEdge(eye.zCoord, look.zCoord, chunkZ)));
            next = Math.min(next, start + 96);
            if (next <= start) return null;
            MovingObjectPosition hit = world.mouseOverRayTrace(from, pointOnRay(eye, look, Math.max(start, next - 1.0e-7)));
            if (hit != null) return hit;
            start = next;
        }
        return null;
    }

    private static Vec3 pointOnRay(Vec3 eye, Vec3 look, double distance) {
        return Vec3.createVectorHelper(eye.xCoord + look.xCoord * distance,
                eye.yCoord + look.yCoord * distance, eye.zCoord + look.zCoord * distance);
    }

    private static double worldEdge(double origin, double direction) {
        if (direction == 0) return Double.POSITIVE_INFINITY;
        return ((direction > 0 ? WORLD_LIMIT : -WORLD_LIMIT) - origin) / direction;
    }

    private static double chunkEdge(double origin, double direction, int chunk) {
        if (direction == 0) return Double.POSITIVE_INFINITY;
        return ((chunk + (direction > 0 ? 1 : 0)) * 16.0 - origin) / direction;
    }

    public interface ServerAccess {
        ServerActions claritas$wandActions();
    }

    public interface ChunkWindow {
        void claritas$replaceChunkWindow(EntityPlayerMP player);
    }

    public static boolean isLongJump(EntityPlayerMP player, double x, double z) {
        return Math.max(Math.abs(x - player.managedPosX), Math.abs(z - player.managedPosZ)) >= LONG_JUMP_BLOCKS;
    }

    public static void placeWithStagedChunks(EntityPlayerMP player, double x, double y, double z,
            float yaw, float pitch) {
        boolean needsNewChunkWindow = isLongJump(player, x, z);
        player.playerNetServerHandler.setPlayerLocation(x, y, z, yaw, pitch);
        if (needsNewChunkWindow) {
            ((ChunkWindow) player.getServerForPlayer().getChunkTracker()).claritas$replaceChunkWindow(player);
        }
    }

    private record Target(int x, int y, int z, int face) {}
    private record Request(String username, int entityId, int dimension, Target target) {}
    private record Position(double x, double y, double z, float yaw, float pitch) {
        Position(EntityPlayerMP player) {
            this(player.posX, player.boundingBox.minY, player.posZ, player.rotationYaw, player.rotationPitch);
        }
    }
    private record ReturnPoint(EntityPlayerMP player, WorldServer world, Position position) {}

    /** One request slot and return point per integrated server. */
    public static final class ServerActions {
        private final AtomicReference<Request> pending = new AtomicReference<>();
        private ReturnPoint saved;

        public void tick(MinecraftServer server) {
            Request request = pending.getAndSet(null);
            if (request == null) return;
            EntityPlayerMP player = server.getConfigurationManager().getPlayerEntity(request.username());
            if (player == null || player.isDead || player.entityId != request.entityId()
                    || player.dimension != request.dimension() || !player.capabilities.isCreativeMode
                    || !(player.getHeldItem() != null && player.getHeldItem().getItem() instanceof TeleportWand)) return;
            WorldServer world = player.getServerForPlayer();

            if (request.target() == null) {
                if (saved == null || saved.player() != player || saved.world() != world) {
                    message(player, "No return point in this world.");
                } else if (canLand(world, player, saved.position())) {
                    move(player, saved.position(), "Returned to");
                    saved = null;
                } else {
                    message(player, "Your return point is obstructed.");
                }
                return;
            }

            Target target = request.target();
            Chunk destinationChunk=world.theChunkProviderServer.loadChunk(target.x() >> 4, target.z() >> 4);
            int y = target.face() < 0 ? surfaceHeight(destinationChunk,target.x(),target.z()) : target.y();
            if (y < 0) {
                message(player, "There is no terrain at that location.");
                return;
            }
            Position destination = blockCenter(player, target.x(), y + 1, target.z());
            if (!canLand(world, player, destination) && target.face() >= 0) {
                int face = target.face();
                destination = blockCenter(player, target.x() + Facing.offsetsXForSide[face],
                        y + Facing.offsetsYForSide[face], target.z() + Facing.offsetsZForSide[face]);
            }
            if (!canLand(world, player, destination)) {
                message(player, "There is no room to land at that block.");
                return;
            }
            saved = new ReturnPoint(player, world, new Position(player));
            move(player, destination, "Teleported to");
        }

        private static Position blockCenter(EntityPlayerMP player, int x, int y, int z) {
            return new Position(x + 0.5, y, z + 0.5, player.rotationYaw, player.rotationPitch);
        }

        /** The legacy world helper masks X/Z and then performs a world material lookup.
         * Keep the destination chunk and use its local coordinates instead. */
        static int surfaceHeight(Chunk chunk,int worldX,int worldZ){
            int x=worldX&15,z=worldZ&15;
            for(int y=Math.min(255,chunk.getTopFilledSegment()+15);y>=0;--y){
                int id=chunk.getBlockID(x,y,z);
                if(id<=0||id>=Block.blocksList.length)continue;
                Block block=Block.blocksList[id];
                if(block==null)continue;
                Material material=block.blockMaterial;
                if(material.blocksMovement()||material==Material.water)return y;
            }
            return -1;
        }

        private static boolean canLand(WorldServer world, EntityPlayerMP player, Position at) {
            if (at.x() < -WORLD_LIMIT || at.x() >= WORLD_LIMIT || at.z() < -WORLD_LIMIT || at.z() >= WORLD_LIMIT) return false;
            world.theChunkProviderServer.loadChunk((int) Math.floor(at.x() / 16), (int) Math.floor(at.z() / 16));
            return world.getCollidingBoundingBoxes(player, player.boundingBox.getOffsetBoundingBox(
                    at.x() - player.posX, at.y() - player.boundingBox.minY, at.z() - player.posZ)).isEmpty();
        }

        private static void move(EntityPlayerMP player, Position at, String action) {
            if (player.ridingEntity != null) player.mountEntity(null);
            player.motionX = player.motionY = player.motionZ = 0;
            player.fallDistance = 0;
            // Publish the destination first, then replace the old watch area
            // without waiting for a subsequent acknowledged movement packet.
            placeWithStagedChunks(player, at.x(), at.y(), at.z(), at.yaw(), at.pitch());
            message(player, String.format(Locale.ROOT, "%s %.3f, %.3f, %.3f", action, at.x(), at.y(), at.z()));
        }

        private static void message(EntityPlayerMP player, String text) {
            player.sendChatToPlayer(ChatMessageComponent.createFromText("[Teleport Wand] " + text));
        }
    }
}

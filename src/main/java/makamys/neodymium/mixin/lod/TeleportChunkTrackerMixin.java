package makamys.neodymium.mixin.lod;

import api.world.ChunkTracker;
import api.world.ChunkTrackerEntry;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import makamys.neodymium.item.TeleportWand;
import net.minecraft.src.ChunkCoordIntPair;
import net.minecraft.src.EntityPlayerMP;
import net.minecraft.src.MathHelper;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ChunkTracker.class, remap = false)
public abstract class TeleportChunkTrackerMixin implements TeleportWand.ChunkWindow {
    @Mutable @Shadow @Final private int chunkViewDistance;
    @Shadow public abstract void addPlayer(EntityPlayerMP player);
    @Shadow public abstract void removePlayer(EntityPlayerMP player);
    @Invoker("getOrCreateTrackerEntry")
    protected abstract ChunkTrackerEntry claritas$getOrCreateEntry(int x, int z);

    @Unique private final Map<EntityPlayerMP, ArrayDeque<ChunkCoordIntPair>> claritas$landings = new IdentityHashMap<>();
    @Unique private final Map<EntityPlayerMP, Long> claritas$landingFocus = new IdentityHashMap<>();

    @Override
    public void claritas$replaceChunkWindow(EntityPlayerMP player) {
        int x = MathHelper.floor_double(player.posX / 16);
        int z = MathHelper.floor_double(player.posZ / 16);
        removePlayer(player);
        int radius = chunkViewDistance;
        try {
            chunkViewDistance = 0;
            addPlayer(player);
        } finally {
            chunkViewDistance = radius;
        }

        ArrayDeque<ChunkCoordIntPair> pending = new ArrayDeque<>();
        for (int ring = 1; ring <= radius; ++ring) {
            for (int offset = -ring; offset < ring; ++offset) {
                pending.add(new ChunkCoordIntPair(x + offset, z - ring));
                pending.add(new ChunkCoordIntPair(x + ring, z + offset));
                pending.add(new ChunkCoordIntPair(x - offset, z + ring));
                pending.add(new ChunkCoordIntPair(x - ring, z - offset));
            }
        }
        if (!pending.isEmpty()) {
            claritas$landings.put(player, pending);
            claritas$landingFocus.put(player, ((long) x << 32) ^ (z & 0xffffffffL));
        }
    }

    @Inject(method = "update", at = @At("HEAD"))
    private void claritas$streamLanding(CallbackInfo ci) {
        if (claritas$landings.isEmpty()) return;
        long deadline = System.nanoTime() + 4_000_000;
        int remaining = 8;
        var jobs = claritas$landings.entrySet().iterator();
        while (jobs.hasNext() && remaining > 0 && System.nanoTime() < deadline) {
            var job = jobs.next();
            EntityPlayerMP player = job.getKey();
            if (player.isDead) {
                jobs.remove();
                claritas$landingFocus.remove(player);
                continue;
            }
            ArrayDeque<ChunkCoordIntPair> pending = job.getValue();
            while (!pending.isEmpty() && remaining > 0 && System.nanoTime() < deadline) {
                ChunkCoordIntPair chunk = pending.removeFirst();
                claritas$getOrCreateEntry(chunk.chunkXPos, chunk.chunkZPos).addPlayerWatching(player);
                --remaining;
            }
            if (pending.isEmpty()) {
                jobs.remove();
                claritas$landingFocus.remove(player);
            }
        }
    }

    @Inject(method = "updateMovingPlayer", at = @At("HEAD"), cancellable = true)
    private void claritas$moveDuringLanding(EntityPlayerMP player, CallbackInfo ci) {
        ArrayDeque<ChunkCoordIntPair> pending = claritas$landings.get(player);
        if (pending == null) return;
        if (Math.max(Math.abs(player.posX - player.managedPosX), Math.abs(player.posZ - player.managedPosZ)) >= 96) {
            claritas$replaceChunkWindow(player);
        } else if (!pending.isEmpty()) {
            int cx = MathHelper.floor_double(player.posX / 16);
            int cz = MathHelper.floor_double(player.posZ / 16);
            long focus = ((long) cx << 32) ^ (cz & 0xffffffffL);
            Long previous = claritas$landingFocus.get(player);
            if (previous == null || previous != focus) {
                claritas$landingFocus.put(player, focus);
                claritas$prioritizeAround(pending, cx, cz);
            }
        }
        ci.cancel();
    }

    @Unique
    private static void claritas$prioritizeAround(ArrayDeque<ChunkCoordIntPair> pending, int cx, int cz) {
        List<ChunkCoordIntPair> near = null;
        ChunkCoordIntPair center = null;
        var it = pending.iterator();
        while (it.hasNext()) {
            ChunkCoordIntPair chunk = it.next();
            int dist = Math.max(Math.abs(chunk.chunkXPos - cx), Math.abs(chunk.chunkZPos - cz));
            if (dist == 0) {
                center = chunk;
                it.remove();
            } else if (dist == 1) {
                if (near == null) near = new ArrayList<>(8);
                near.add(chunk);
                it.remove();
            }
        }
        if (near != null) {
            for (int i = near.size() - 1; i >= 0; --i) pending.addFirst(near.get(i));
        }
        if (center != null) pending.addFirst(center);
    }

    @Inject(method = "removePlayer", at = @At("HEAD"))
    private void claritas$cancelLanding(EntityPlayerMP player, CallbackInfo ci) {
        claritas$landings.remove(player);
        claritas$landingFocus.remove(player);
    }
}

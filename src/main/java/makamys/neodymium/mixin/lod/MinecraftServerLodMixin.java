package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodGenerator;
import makamys.neodymium.benchmark.BenchmarkHooks;
import makamys.neodymium.item.TeleportWand;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Runs the LOD terrain generator at the end of each (integrated) server tick. */
@Mixin(MinecraftServer.class)
public class MinecraftServerLodMixin implements TeleportWand.ServerAccess {
    private long nd$tickStart;

    @Unique private volatile boolean claritas$stopped;
    @Unique private final TeleportWand.ServerActions claritas$wand = new TeleportWand.ServerActions();

    @Override
    public TeleportWand.ServerActions claritas$wandActions() {
        return claritas$wand;
    }

    // Publish shutdown after save and singleton cleanup, regardless of who owns the cleanup hook.
    @Inject(method = "run", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;systemExitNow()V"))
    private void claritas$publishShutdown(CallbackInfo ci) {
        claritas$stopped = true;
    }

    @Inject(method = "isServerStopped", at = @At("HEAD"), cancellable = true)
    private void claritas$serverStopped(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(claritas$stopped);
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void nd$onTickStart(CallbackInfo ci) {
        nd$tickStart = System.nanoTime();
        BenchmarkHooks.applyCameraJump((MinecraftServer) (Object) this);
        claritas$wand.tick((MinecraftServer) (Object) this);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void nd$onTick(CallbackInfo ci) {
        LodGenerator.onServerTick((MinecraftServer) (Object) this, nd$tickStart);
    }
}

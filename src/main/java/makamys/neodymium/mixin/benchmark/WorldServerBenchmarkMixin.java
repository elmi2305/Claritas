package makamys.neodymium.mixin.benchmark;

import makamys.neodymium.benchmark.RendererBenchmark;
import net.minecraft.src.Entity;
import net.minecraft.src.EntityPlayer;
import net.minecraft.src.WorldServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldServer.class)
public abstract class WorldServerBenchmarkMixin {
    @Inject(method = "updateEntityWithOptionalForce", at = @At("HEAD"), cancellable = true)
    private void claritas$freezeEntity(Entity entity, boolean force, CallbackInfo ci) {
        if (RendererBenchmark.freezeEntities && !(entity instanceof EntityPlayer)) ci.cancel();
    }
}

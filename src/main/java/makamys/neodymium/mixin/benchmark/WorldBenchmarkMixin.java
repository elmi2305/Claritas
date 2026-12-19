package makamys.neodymium.mixin.benchmark;

import makamys.neodymium.benchmark.RendererBenchmark;
import net.minecraft.src.Entity;
import net.minecraft.src.EntityPlayer;
import net.minecraft.src.World;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(World.class)
public abstract class WorldBenchmarkMixin {
    @Inject(method = "updateEntityWithOptionalForce", at = @At("HEAD"), cancellable = true)
    private void claritas$freezeEntity(Entity entity, boolean force, CallbackInfo ci) {
        if (RendererBenchmark.freezeEntities && !(entity instanceof EntityPlayer)) ci.cancel();
    }

    @Redirect(method = "updateEntities", at = @At(value = "FIELD",
            target = "Lnet/minecraft/src/Entity;ticksExisted:I", opcode = Opcodes.PUTFIELD))
    private void claritas$freezeWeatherAge(Entity entity, int age) {
        if (!RendererBenchmark.freezeEntities) entity.ticksExisted = age;
    }

    @Redirect(method = "updateEntities", at = @At(value = "INVOKE", target = "Lnet/minecraft/src/Entity;onUpdate()V"))
    private void claritas$freezeWeather(Entity entity) {
        if (!RendererBenchmark.freezeEntities) entity.onUpdate();
    }
}

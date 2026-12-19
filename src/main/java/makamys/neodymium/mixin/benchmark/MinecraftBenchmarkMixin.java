package makamys.neodymium.mixin.benchmark;

import makamys.neodymium.benchmark.RendererBenchmark;
import makamys.neodymium.benchmark.RendererGpuProfiler;
import makamys.neodymium.lod.LodManager;
import net.minecraft.src.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftBenchmarkMixin {
    @Unique private RendererGpuProfiler.Span claritas$worldProfile;

    @Inject(method = "runGameLoop", at = @At("HEAD"))
    private void claritas$beforeFrame(CallbackInfo ci) {
        RendererBenchmark.beforeFrame((Minecraft)(Object)this);
    }

    @Inject(method = "runGameLoop", at = @At("RETURN"))
    private void claritas$afterFrame(CallbackInfo ci) {
        LodManager.finishClientWorkDiagnostics();
        RendererGpuProfiler.poll();
        RendererBenchmark.afterFrame((Minecraft)(Object)this);
    }

    @Inject(method = "runGameLoop", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/src/EntityRenderer;updateCameraAndRender(F)V"))
    private void claritas$profileWorldStart(CallbackInfo ci) {
        claritas$worldProfile = RendererGpuProfiler.begin("world-frame");
    }

    @Inject(method = "runGameLoop", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/src/EntityRenderer;updateCameraAndRender(F)V", shift = At.Shift.AFTER))
    private void claritas$profileWorldEnd(CallbackInfo ci) {
        RendererGpuProfiler.end(claritas$worldProfile);
    }

    @Inject(method = "setIngameFocus", at = @At("HEAD"), cancellable = true)
    private void claritas$unattendedVisual(CallbackInfo ci) {
        if (RendererBenchmark.unattendedVisual()) ci.cancel();
    }
}

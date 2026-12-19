package makamys.neodymium.mixin.benchmark;

import makamys.neodymium.benchmark.RendererBenchmark;
import net.minecraft.src.SoundManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Optional benchmark isolation from the legacy native OpenAL audio backend. */
@Mixin(SoundManager.class)
public abstract class SoundBenchmarkMixin {
    @Inject(method="tryToSetLibraryAndCodecs",at=@At("HEAD"),cancellable=true)
    private void claritas$benchmarkAudio(CallbackInfo ci){
        if(RendererBenchmark.audioDisabled())ci.cancel();
    }
}

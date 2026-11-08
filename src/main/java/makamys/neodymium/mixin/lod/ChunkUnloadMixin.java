package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodManager;
import net.minecraft.src.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkProviderClient.class)
public abstract class ChunkUnloadMixin {
    @Inject(method = "unloadChunk", at = @At("HEAD"))
    private void claritas$retain(int x, int z, CallbackInfo ci) {
        LodManager.captureBeforeUnload(((ChunkProviderClient) (Object) this).provideChunk(x, z));
    }
}

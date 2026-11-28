package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodHooks;
import makamys.neodymium.lod.LodVisitedRegions;
import net.minecraft.src.Chunk;
import net.minecraft.src.ChunkProviderServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkProviderServer.class)
public class ServerChunkResidencyMixin implements LodHooks.ServerResidency {
    @Unique private final LodVisitedRegions claritas$visitedRegions = new LodVisitedRegions();

    @Inject(method = "loadChunk", at = @At("HEAD"))
    private void claritas$markLoaded(int x, int z, CallbackInfoReturnable<Chunk> cir) {
        claritas$visitedRegions.markLoaded(x, z);
    }

    @Override
    public LodVisitedRegions claritas$visitedRegions() {
        return claritas$visitedRegions;
    }
}

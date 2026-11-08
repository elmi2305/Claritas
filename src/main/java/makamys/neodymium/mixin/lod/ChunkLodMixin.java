package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.*;
import net.minecraft.src.Chunk;
import net.minecraft.src.World;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Chunk.class)
public abstract class ChunkLodMixin implements LodHooks.ChunkData {
    @Shadow public World worldObj;
    @Shadow @Final public int xPosition, zPosition;
    @Unique private long claritas$version;

    public long claritas$dataVersion() { return claritas$version; }

    @Inject(method = "fillChunk", at = @At("RETURN"))
    private void claritas$received(byte[] data, int primaryMask, int addMask, boolean full, CallbackInfo ci) {
        if (worldObj == null || !worldObj.isRemote) return;
        if (full) {
            claritas$version = ++LodHooks.clientDataRevision;
            LodManager.markClientChunkReceived(xPosition, zPosition);
        } else LodManager.markClientChunkDirty(xPosition, zPosition);
    }
}

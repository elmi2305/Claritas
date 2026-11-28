package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.*;
import net.minecraft.src.Chunk;
import net.minecraft.src.World;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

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

    @Inject(method = "setBlockIDWithMetadata", at = @At("HEAD"))
    private void claritas$blockChanged(int x,int y,int z,int id,int meta,CallbackInfoReturnable<Boolean> ci){
        if(worldObj==null||!worldObj.isRemote)return;
        Chunk chunk=(Chunk)(Object)this;
        LodManager.markClientBlockDirty(xPosition,zPosition,x,y,z,chunk.getBlockID(x,y,z),chunk.getBlockMetadata(x,y,z),id,meta);
    }

    @Inject(method = "setBlockMetadata", at = @At("HEAD"))
    private void claritas$metadataChanged(int x,int y,int z,int meta,CallbackInfoReturnable<Boolean> ci){
        if(worldObj==null||!worldObj.isRemote)return;
        Chunk chunk=(Chunk)(Object)this;int id=chunk.getBlockID(x,y,z);
        LodManager.markClientBlockDirty(xPosition,zPosition,x,y,z,id,chunk.getBlockMetadata(x,y,z),id,meta);
    }
}

package makamys.neodymium.mixin.lod;

import java.util.Iterator;
import java.util.LinkedList;
import makamys.neodymium.config.Config;
import makamys.neodymium.lod.PopulatedChunkIterator;
import net.minecraft.server.MinecraftServer;
import net.minecraft.src.ChunkCoordIntPair;
import net.minecraft.src.EntityPlayerMP;
import net.minecraft.src.IntegratedServer;
import net.minecraft.src.WorldServer;
import net.minecraft.src.WorldType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(EntityPlayerMP.class)
public abstract class ChunkSendMixin {
    @Shadow public MinecraftServer mcServer;
    @Shadow public abstract WorldServer getServerForPlayer();

    @Redirect(method = "sendChunksToClient", at = @At(value = "INVOKE",
            target = "Ljava/util/LinkedList;iterator()Ljava/util/Iterator;"))
    private Iterator<ChunkCoordIntPair> claritas$waitForPopulation(LinkedList<ChunkCoordIntPair> chunks) {
        EntityPlayerMP player = (EntityPlayerMP) (Object) this;
        WorldServer world = getServerForPlayer();
        WorldType type = world.getWorldInfo().getTerrainType();
        if (!Config.enabled || !Config.lodEnabled || !(mcServer instanceof IntegratedServer)
                || !player.getEntityName().equals(mcServer.getServerOwner()) || world.provider.dimensionId != 0
                || (type != WorldType.DEFAULT && type != WorldType.LARGE_BIOMES)) {
            return chunks.iterator();
        }

        return new PopulatedChunkIterator(chunks.listIterator(), world.theChunkProviderServer);
    }
}

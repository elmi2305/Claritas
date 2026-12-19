package makamys.neodymium.mixin.lod;

import btw.client.render.entity.VerticalWindMillRenderer;
import btw.client.render.entity.WindmillRenderer;
import makamys.neodymium.lod.SavedEntityProxies;
import net.minecraft.src.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The native renderers skip missing chunks; bypass only during our proxy draw. */
@Mixin(value = {WindmillRenderer.class, VerticalWindMillRenderer.class}, remap = false)
public abstract class SavedWindmillRendererMixin {
    // These BTW overrides use Minecraft's named method in dev and its intermediary name in packaged clients.
    @Redirect(method = {"doRender(Lnet/minecraft/src/Entity;DDDFF)V", "method_1532(Lnet/minecraft/class_864;DDDFF)V"},
            remap = false, require = 1, at = @At(value = "INVOKE", remap = true,
            target = "Lnet/minecraft/src/World;checkChunksExist(IIIIII)Z"))
    private boolean claritas$proxyChunkCheck(World world, int x1, int y1, int z1, int x2, int y2, int z2) {
        return SavedEntityProxies.renderingProxy() || world.checkChunksExist(x1,y1,z1,x2,y2,z2);
    }
}

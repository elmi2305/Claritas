package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodManager;
import makamys.neodymium.lod.LodSettings;
import makamys.neodymium.lod.LodZoom;
import net.minecraft.src.Entity;
import net.minecraft.src.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Allows an already-loaded entity to remain visible when the zoom makes it occupy real screen pixels. */
@Mixin(Entity.class)
public abstract class EntityZoomRangeMixin {
    private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("neodymium.lod.zoomedEntities", "true"));
    private static final double MIN_PROJECTED_PIXELS = Math.max(1.0, Double.parseDouble(System.getProperty("neodymium.lod.zoomedEntityMinPixels", "3.0")));
    private static double cachedZoom = Double.NaN;
    private static float cachedBaseFov = Float.NaN;
    private static int cachedDisplayHeight = -1;
    private static double cachedDistancePerEdge;

    @Inject(method = "isInRangeToRenderDist", at = @At("RETURN"), cancellable = true)
    private void claritas$zoomedEntityRange(double distanceSquared, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValue() || !ENABLED || !LodManager.isActive()) return;
        double zoom = LodZoom.magnification();
        if (zoom <= 1.05) return;

        Entity entity = (Entity)(Object)this;
        var visual = entity.getVisualBoundingBox();
        var box = visual != null ? visual : entity.boundingBox;
        if (box == null) return;
        double edge = box.getAverageEdgeLength() * entity.renderDistanceWeight;
        if (!(edge > 0.0)) return;

        Minecraft mc = Minecraft.getMinecraft();
        if (mc.displayHeight <= 0) return;
        float baseFov = 70.0f + mc.gameSettings.fovSetting * 40.0f;
        if (cachedZoom != zoom || cachedBaseFov != baseFov || cachedDisplayHeight != mc.displayHeight) {
            cachedZoom = zoom;
            cachedBaseFov = baseFov;
            cachedDisplayHeight = mc.displayHeight;
            double pixelScale = zoom * mc.displayHeight / (2.0 * Math.tan(Math.toRadians(baseFov) * 0.5));
            cachedDistancePerEdge = pixelScale / MIN_PROJECTED_PIXELS;
        }
        double maxDistance = Math.min(LodSettings.radius(),edge * cachedDistancePerEdge);
        if (distanceSquared < maxDistance * maxDistance) cir.setReturnValue(true);
    }
}

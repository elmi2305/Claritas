package makamys.neodymium.mixin.lod;

import net.minecraft.src.IntCache;
import org.spongepowered.asm.mixin.*;

import java.util.ArrayList;
import java.util.List;

@Mixin(IntCache.class)
public class IntCacheMixin
{
    // GenLayer scratch buffers belong to one thread for their entire reset/use cycle.
    @Unique private static final ThreadLocal<makamys.neodymium.lod.BiomeScratch> LOCAL = ThreadLocal.withInitial(makamys.neodymium.lod.BiomeScratch::new);
    @Overwrite
    public static int[] getIntCache(int size) { return LOCAL.get().getIntCache(size); }
    @Overwrite
    public static void resetIntCache() { LOCAL.get().resetIntCache(); }
    @Overwrite
    public static String func_85144_b() { return LOCAL.get().func_85144_b(); }
}

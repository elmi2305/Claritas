package makamys.neodymium.mixin;
import java.lang.reflect.*;
import net.minecraft.src.*;

/** The actual section cache must reuse unchanged views and reject every changed bounding coordinate. */
public class NativeFrustumCacheCheck {
    static final class Section extends MixinWorldRenderer {
        int calls;boolean next;
        @Override public void updateInFrustum(ICamera camera){++calls;isInFrustum=next;}
    }
    static Object unsafe;static Method allocate;
    static <T>T blank(Class<T> type)throws Exception{return type.cast(allocate.invoke(unsafe,type));}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        Section section=blank(Section.class);AxisAlignedBB box=blank(AxisAlignedBB.class);section.rendererBoundingBox=box;
        section.next=true;section.claritas$clip(null,1);
        for(int i=0;i<10000;++i){section.next=false;section.claritas$clip(null,1);if(!section.isInFrustum)throw new AssertionError("Reused result changed");}
        if(section.calls!=1)throw new AssertionError("Repeated unchanged plane tests");
        section.claritas$clip(null,2);if(section.calls!=2||section.isInFrustum)throw new AssertionError("Camera/projection revision ignored");
        int calls=2;
        for(String coordinate:new String[]{"minX","minY","minZ","maxX","maxY","maxZ"}){
            f=AxisAlignedBB.class.getField(coordinate);f.setDouble(box,f.getDouble(box)+1);section.next=!section.next;
            section.claritas$clip(null,2);if(section.calls!=++calls||section.isInFrustum!=section.next)throw new AssertionError("Changed "+coordinate+" reused old visibility");
        }
        section.rendererBoundingBox=blank(AxisAlignedBB.class);section.claritas$clip(null,2);if(section.calls!=++calls)throw new AssertionError("Replacement bounds ignored");
        Section newlyFilled=blank(Section.class);newlyFilled.rendererBoundingBox=box;newlyFilled.claritas$clip(null,2);
        if(newlyFilled.calls!=1)throw new AssertionError("Newly nonempty section had no initial test");
        System.out.println("PASS: 10000 unchanged section views reuse one test; camera/projection changes, all six mutable bounds, replacement boxes and newly nonempty sections require fresh tests");
    }
}

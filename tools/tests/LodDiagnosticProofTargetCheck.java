package makamys.neodymium.lod;
import java.lang.reflect.*;
import net.minecraft.src.*;

/** A cached proof outside the active skyline or from a replaced chunk is not an edit target. */
public class LodDiagnosticProofTargetCheck {
    static Object unsafe;static Method allocate;
    static <T>T blank(Class<T> c)throws Exception{return c.cast(allocate.invoke(unsafe,c));}
    static void set(Object o,Class<?> c,String name,Object value)throws Exception{Field f=c.getDeclaredField(name);f.setAccessible(true);f.set(o,value);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        LodManager manager=blank(LodManager.class);WorldClient world=blank(WorldClient.class);Chunk original=blank(Chunk.class);Chunk[] current={original};
        IChunkProvider provider=(IChunkProvider)Proxy.newProxyInstance(IChunkProvider.class.getClassLoader(),new Class<?>[]{IChunkProvider.class},(proxy,method,values)->{
            if(method.getName().equals("provideChunk"))return current[0];throw new AssertionError(method);
        });
        set(world,World.class,"chunkProvider",provider);set(manager,LodManager.class,"world",world);LodLongSet columns=new LodLongSet();set(manager,LodManager.class,"horizonColumns",columns);
        Class<?> type=Class.forName("makamys.neodymium.lod.LodManager$HorizonProof");Constructor<?> ctor=type.getDeclaredConstructor(Chunk.class,long.class,int.class,int.class,int[].class);ctor.setAccessible(true);
        Object proof=ctor.newInstance(original,1L,1,60,new int[16]);Method usable=LodManager.class.getDeclaredMethod("currentHorizonProof",long.class,type);usable.setAccessible(true);long key=LodMath.chunkKey(-1,2);
        if((boolean)usable.invoke(manager,key,proof))throw new AssertionError("Inactive cached proof accepted");
        columns.add(key);if(!(boolean)usable.invoke(manager,key,proof))throw new AssertionError("Current active proof rejected");
        current[0]=blank(Chunk.class);if((boolean)usable.invoke(manager,key,proof))throw new AssertionError("Replaced chunk accepted");
        current[0]=null;if((boolean)usable.invoke(manager,key,proof))throw new AssertionError("Unloaded chunk accepted");
        System.out.println("PASS: diagnostic edit targets require active skyline membership and current chunk identity, rejecting cached, replaced and unloaded chunks");
    }
}

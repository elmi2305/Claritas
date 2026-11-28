package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Real refill entry point must enforce the same short cooldown and backlog cap on the ground. */
public class LodDataRefillCheck {
    static LodManager manager;
    static Field field(String name)throws Exception{Field f=LodManager.class.getDeclaredField(name);f.setAccessible(true);return f;}
    static void set(String name,Object value)throws Exception{field(name).set(manager,value);}
    static long last()throws Exception{return field("lastRefillMs").getLong(manager);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        manager=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(f.get(null),LodManager.class);
        ConcurrentLinkedQueue<Runnable> queue=new ConcurrentLinkedQueue<>();set("mainQueue",queue);LodLongMap<Long> requested=new LodLongMap<>();set("requested",requested);
        set("ioOutstanding",new AtomicInteger());set("leaves",Collections.emptyList());set("workLeaves",Collections.emptyList());set("focusLeaves",Collections.emptyList());
        Method refill=LodManager.class.getDeclaredMethod("requestData",long.class);refill.setAccessible(true);
        for(double height:new double[]{68,65536}){
            set("camY",height);set("lastRefillMs",1000L);refill.invoke(manager,1005L);
            if(last()!=1000)throw new AssertionError("Refill ignored cooldown at height "+height);
            refill.invoke(manager,1008L);if(last()!=1008)throw new AssertionError("Refill remained tick-limited at height "+height);
            refill.invoke(manager,1009L);if(last()!=1008)throw new AssertionError("Repeated frame bypassed cooldown");
        }
        for(int i=0;i<513;++i)queue.add(()->{});refill.invoke(manager,1020L);
        if(last()!=1008)throw new AssertionError("Sample backlog cap ignored");
        queue.clear();refill.invoke(manager,1020L);if(last()!=1020)throw new AssertionError("Drained sample backlog did not resume");
        requested.put(1,39_999L);requested.put(2,40_001L);requested.put(3,-99_999L);requested.put(4,-100_001L);requested.put(5,-100_000L);
        refill.invoke(manager,100_000L);
        if(requested.size()!=3||requested.containsKey(1)||requested.containsKey(3)||!requested.containsKey(2)||!requested.containsKey(4)||!requested.containsKey(5))
            throw new AssertionError("Primitive request expiry/backoff changed its strict boundaries");
        System.out.println("PASS: ground and sky refill share 8 ms cooldown; repeated frames stay bounded; sample backlog pauses and resumes requests");
    }
}

package makamys.neodymium.lod;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Multiple producers, exactly one consumer (the owner of the live store).
 * Completed, already authorized raw contacts get first claim. A sealed
 * bridge's generated inputs may only use an otherwise free fast poll.
 * Keep every callback and preserve FIFO within each lane. Sharing the poll
 * cursor across frames ensures a tiny time slice cannot starve ordinary work.
 * All lanes share the same incoming budget.
 */
final class LodFirstArrivals {
    private final ConcurrentLinkedQueue<Runnable> normal=new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Runnable> front=new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Runnable> supports=new ConcurrentLinkedQueue<>();
    private long ordinaryDelivered,bridgeDelivered;
    private int burst;
    private long delivered;

    void add(Runnable callback){normal.add(callback);}
    void first(Runnable callback){front.add(callback);}
    void support(Runnable callback){supports.add(callback);}
    int size(){return normal.size()+front.size()+supports.size();}
    boolean isEmpty(){return normal.isEmpty()&&front.isEmpty()&&supports.isEmpty();}
    long normalCount(){return ordinaryDelivered;}
    long bridgeCount(){return bridgeDelivered;}
    long delivered(){return delivered;}

    private Runnable urgent(){
        Runnable work=front.poll();
        if(work!=null)++delivered;
        else if((work=supports.poll())!=null)++bridgeDelivered;
        if(work!=null)++burst;
        return work;
    }

    Runnable poll(){
        Runnable ready;
        if(burst<4&&(ready=urgent())!=null)return ready;
        burst=0;
        if((ready=normal.poll())!=null){++ordinaryDelivered;return ready;}
        return urgent();
    }
}

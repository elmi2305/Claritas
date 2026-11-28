package makamys.neodymium.sound;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Commands and playback snapshots avoid the library monitor; its sound thread remains the only processor. */
public final class SoundCommandBridge<C> {
    private static final class Status {
        volatile boolean playing,acknowledged;
        Status(boolean playing,boolean acknowledged){this.playing=playing;this.acknowledged=acknowledged;}
    }
    private static final class Pending<C> {
        final C command;final Status status;
        Pending(C command,Status status){this.command=command;this.status=status;}
    }
    private final ConcurrentLinkedQueue<Pending<C>> ingress=new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String,Status> statuses=new ConcurrentHashMap<>();
    private final AtomicInteger pending=new AtomicInteger(),peak=new AtomicInteger();
    private final AtomicLong submitted=new AtomicLong(),drained=new AtomicLong(),snapshots=new AtomicLong();
    private volatile int playingSources;
    private final AtomicLong observedPlaying=new AtomicLong();

    /** Null prediction retains the prior state until this control has actually been processed. */
    public synchronized void offer(C command,String source,Boolean prediction){
        if(command==null)throw new IllegalArgumentException("Null is reserved for the sound-thread drain");
        Status status=null;
        if(source!=null){
            Status previous=statuses.get(source);
            status=new Status(prediction!=null?prediction:previous!=null&&previous.playing,false);
            statuses.put(source,status);
        }
        int count=pending.incrementAndGet();peak.accumulateAndGet(count,Math::max);submitted.incrementAndGet();
        ingress.add(new Pending<>(command,status));
    }
    /** Called by the original command processor before it processes its normal queue. */
    public int drainTo(Consumer<C> queue,int limit){
        int count=0;Pending<C> work;
        while(count<limit&&(work=ingress.poll())!=null){
            queue.accept(work.command);
            if(work.status!=null)work.status.acknowledged=true;
            pending.decrementAndGet();drained.incrementAndGet();++count;
        }
        return count;
    }
    public boolean hasPending(){return !ingress.isEmpty();}
    public boolean playing(String source){Status status=source==null?null:statuses.get(source);return status!=null&&status.playing;}
    public boolean playing(){for(Status status:statuses.values())if(status.playing)return true;return false;}

    /** Caller holds the library lock after the original batch completes. Never calls the library on readers. */
    public void refresh(Set<String> sourceNames,Predicate<String> isPlaying){
        int actualPlaying=0;
        for(String name:sourceNames){
            Status status=statuses.get(name);
            if(status==null){
                boolean active=isPlaying.test(name);if(active)++actualPlaying;
                Status discovered=new Status(active,true);statuses.putIfAbsent(name,discovered);
            }else if(status.acknowledged){
                // A concurrent play/stop replaces the entry, so this old publication cannot overwrite it.
                boolean active=isPlaying.test(name);if(active)++actualPlaying;status.playing=active;
            }
        }
        for(Map.Entry<String,Status> entry:statuses.entrySet()){
            Status status=entry.getValue();
            if(status.acknowledged&&!sourceNames.contains(entry.getKey()))statuses.remove(entry.getKey(),status);
        }
        playingSources=actualPlaying;observedPlaying.addAndGet(actualPlaying);snapshots.incrementAndGet();
    }
    /** Original cleanup joins its processor before this clears references. */
    public synchronized void clear(){Pending<C> work;while((work=ingress.poll())!=null)pending.decrementAndGet();statuses.clear();playingSources=0;}
    public Map<String,Object> statistics(){
        Map<String,Object> out=new LinkedHashMap<>();out.put("policy","queued-snapshot-v1");
        out.put("submitted",submitted.get());out.put("drained",drained.get());out.put("pending",pending.get());out.put("pendingPeak",peak.get());
        out.put("sources",statuses.size());out.put("snapshots",snapshots.get());out.put("playingSources",playingSources);
        out.put("observedPlayingSources",observedPlaying.get());return out;
    }
    public interface Access {Map<String,Object> claritas$soundCommands();}
}

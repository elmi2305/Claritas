package makamys.neodymium.sound;

import java.util.*;
import java.util.concurrent.*;

/** Command order, pending controls, source reuse, cleanup and nonblocking readers under blocked processing. */
public class SoundCommandBridgeCheck {
    static void require(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        SoundCommandBridge<Integer> bridge=new SoundCommandBridge<>();List<Integer> commands=new ArrayList<>();
        for(int i=0;i<10000;i++)bridge.offer(i,null,null);
        while(bridge.hasPending())require(bridge.drainTo(commands::add,127)<=127,"Unbounded batch");
        require(commands.size()==10000,"Lost commands");for(int i=0;i<commands.size();i++)require(commands.get(i)==i,"Command order changed");
        require(((Number)bridge.statistics().get("pending")).intValue()==0,"Pending accounting leaked");
        bridge.offer(1,"voice",true);bridge.refresh(Set.of(),name->false);
        require(bridge.playing("voice"),"Pending play removed before processing");
        bridge.drainTo(commands::add,127);bridge.refresh(Set.of("voice"),name->true);require(bridge.playing("voice"),"Processed play lost");
        bridge.refresh(Set.of("voice"),name->{bridge.offer(2,"voice",false);return true;});
        require(!bridge.playing("voice"),"Old snapshot overwrote a concurrent stop");
        bridge.drainTo(commands::add,127);bridge.refresh(Set.of(),name->false);require(!bridge.playing("voice"),"Stopped absent source retained");
        bridge.offer(3,"voice",true);bridge.drainTo(commands::add,127);
        bridge.refresh(Set.of("voice"),name->{bridge.offer(4,"voice",true);return false;});
        require(bridge.playing("voice"),"Old source result overwrote reused identifier");
        bridge.drainTo(commands::add,127);bridge.refresh(Set.of("voice"),name->true);
        bridge.offer(5,"voice",null);require(bridge.playing("voice"),"Nonplaying control changed optimistic status");
        bridge.refresh(Set.of(),name->false);require(bridge.playing("voice"),"Undrained replacement dropped");
        bridge.drainTo(commands::add,127);bridge.refresh(Set.of(),name->false);require(!bridge.playing(),"Retired source retained");

        SoundCommandBridge<Integer> blocked=new SoundCommandBridge<>();CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            blocked.offer(0,"voice",true);
            Future<?> consumer=pool.submit(()->blocked.drainTo(command->{entered.countDown();try{release.await();}catch(InterruptedException e){throw new RuntimeException(e);}},1));
            require(entered.await(5,TimeUnit.SECONDS),"Processor did not enter blocked backend");
            Future<?> producer=pool.submit(()->{for(int i=1;i<=1000;i++){blocked.offer(i,"voice",true);require(blocked.playing("voice"),"Reader waited for pending backend");}});
            producer.get(5,TimeUnit.SECONDS); // Must finish while the processor is still held.
            require(release.getCount()==1,"Backend released before the producer finished");release.countDown();consumer.get(5,TimeUnit.SECONDS);
            List<Integer> tail=new ArrayList<>();while(blocked.hasPending())blocked.drainTo(tail::add,127);
            require(tail.size()==1000,"Blocked batch lost subsequent writes");for(int i=0;i<tail.size();i++)require(tail.get(i)==i+1,"Blocked producer order changed");
        }finally{release.countDown();pool.shutdownNow();}
        // Producers serialize only publication, never backend work. The final prediction must
        // describe the final queued control even when several callers reuse one source.
        SoundCommandBridge<Integer> concurrent=new SoundCommandBridge<>();ExecutorService producers=Executors.newFixedThreadPool(4);
        try{
            List<Future<?>> jobs=new ArrayList<>();
            for(int writer=0;writer<4;writer++){final int id=writer;jobs.add(producers.submit(()->{
                for(int i=0;i<10000;i++){int command=id*10000+i;concurrent.offer(command,"shared",(command&1)==0);}
            }));}
            for(Future<?> job:jobs)job.get(10,TimeUnit.SECONDS);
            List<Integer> all=new ArrayList<>();while(concurrent.hasPending())concurrent.drainTo(all::add,127);
            require(all.size()==40000&&new HashSet<>(all).size()==40000,"Concurrent producer commands lost or repeated");
            int[] prior={-1,-1,-1,-1};for(int command:all){int writer=command/10000,index=command%10000;require(index>prior[writer],"Producer order changed");prior[writer]=index;}
            require(concurrent.playing("shared")==((all.get(all.size()-1)&1)==0),"Prediction disagrees with final queued control");
        }finally{producers.shutdownNow();}
        bridge.offer(9,"unused",true);bridge.clear();require(!bridge.hasPending()&&!bridge.playing(),"Cleanup retained commands or status");
        bridge.offer(10,"new",true);bridge.drainTo(commands::add,1);bridge.refresh(Set.of("new"),name->true);require(bridge.playing("new"),"Reinitialization after cleanup failed");
        bridge.refresh(Set.of(),name->false);require(((Number)bridge.statistics().get("sources")).intValue()==0,"Missing library sources leaked status records");
        System.out.println("PASS: 10000 ordered commands, bounded drains, pending play/stop, concurrent publication and identifier reuse; writers/readers finish while backend is blocked; cleanup/reinitialization retires status");
    }
}

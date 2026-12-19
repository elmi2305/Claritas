package makamys.neodymium.renderer;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.*;

/** Optional native terrain attribution; CPU time separates actual work from waits and preemption. */
public final class NativeWorkTrace {
    public static final boolean ENABLED=Boolean.getBoolean("neodymium.lod.debugWork");
    public enum Stage { SECTION, CAPTURE, PACK }
    private static final ThreadMXBean threads=ENABLED?ManagementFactory.getThreadMXBean():null;
    private static final boolean cpuSupported=ENABLED&&threads.isCurrentThreadCpuTimeSupported()&&threads.isThreadCpuTimeEnabled();
    private static final int stages=Stage.values().length;
    private static final long[] calls=ENABLED?new long[stages]:null,totalWall=ENABLED?new long[stages]:null,totalCpu=ENABLED?new long[stages]:null;
    private static final long[] maxWall=ENABLED?new long[stages]:null,maxCpu=ENABLED?new long[stages]:null;
    private static final ArrayDeque<Map<String,Object>> slow=ENABLED?new ArrayDeque<>():null;
    private static long cpuIntervalsExceedingWall,minPositiveCpuDelta=Long.MAX_VALUE;
    public static final class Sample {
        final long wall,cpu;
        Sample(){wall=System.nanoTime();cpu=cpuSupported?threads.getCurrentThreadCpuTime():-1;}
    }
    public static Sample begin(){
        if(!ENABLED)return null;
        String name=Thread.currentThread().getName();
        return name.equals("main")||name.equals("Minecraft main thread")||name.equals("Client thread")?new Sample():null;
    }
    public static void end(Stage stage,Sample start,int x,int y,int z){
        if(!ENABLED||start==null)return;
        long wall=System.nanoTime()-start.wall,cpu=cpuSupported?threads.getCurrentThreadCpuTime()-start.cpu:0;
        int at=stage.ordinal();++calls[at];totalWall[at]+=wall;totalCpu[at]+=cpu;
        maxWall[at]=Math.max(maxWall[at],wall);maxCpu[at]=Math.max(maxCpu[at],cpu);
        if(cpu>0)minPositiveCpuDelta=Math.min(minPositiveCpuDelta,cpu);
        if(cpu>wall+1_000_000L)++cpuIntervalsExceedingWall;
        if(wall>=5_000_000L){
            Map<String,Object> event=new LinkedHashMap<>();event.put("stage",stage.name());event.put("position",Arrays.asList(x,y,z));
            event.put("wallMillis",wall/1e6);event.put("cpuMillis",cpuSupported?cpu/1e6:null);event.put("endedUtcMillis",System.currentTimeMillis());
            if(slow.size()==64)slow.removeFirst();slow.addLast(event);
        }
    }
    public static void reset(){
        if(!ENABLED)return;
        for(long[] values:new long[][]{calls,totalWall,totalCpu,maxWall,maxCpu})Arrays.fill(values,0);slow.clear();cpuIntervalsExceedingWall=0;minPositiveCpuDelta=Long.MAX_VALUE;
    }
    public static Map<String,Object> snapshot(){
        Map<String,Object> out=new LinkedHashMap<>();out.put("cpuTimeSupported",cpuSupported);
        out.put("definition","Inclusive client-thread native-section, capture and packing wall/CPU intervals; stages overlap. Thread CPU excludes waits/preemption. This adds profiling overhead and is not an FPS sample.");
        if(!ENABLED)return out;
        out.put("cpuIntervalsExceedingWall",cpuIntervalsExceedingWall);
        out.put("minimumPositiveCpuDeltaMillis",minPositiveCpuDelta==Long.MAX_VALUE?null:minPositiveCpuDelta/1e6);
        out.put("cpuResolutionNote","CPU counters may be quantized. When CPU deltas exceed wall intervals, individual CPU maxima are not precise per-job costs; use aggregate CPU, wall events and JFR.");
        for(Stage stage:Stage.values()){
            int i=stage.ordinal();Map<String,Object> values=new LinkedHashMap<>();values.put("calls",calls[i]);
            values.put("totalWallMillis",totalWall[i]/1e6);values.put("totalCpuMillis",cpuSupported?totalCpu[i]/1e6:null);
            values.put("maxWallMillis",maxWall[i]/1e6);values.put("maxCpuMillis",cpuSupported?maxCpu[i]/1e6:null);out.put(stage.name(),values);
        }
        out.put("lastIntervalsAbove5ms",new ArrayList<>(slow));return out;
    }
    private NativeWorkTrace(){}
}

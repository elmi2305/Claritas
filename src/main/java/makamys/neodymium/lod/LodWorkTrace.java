package makamys.neodymium.lod;

import java.util.*;

/** Optional client-thread wall-time attribution. Never issues GL queries or writes files. */
final class LodWorkTrace {
    static final boolean ENABLED=Boolean.getBoolean("neodymium.lod.debugWork");
    enum Op { TICK, SELECT, SAMPLE, CLIENT_SNAPSHOT, REQUESTS, MESH_INPUT, UPLOAD,
        VISIBILITY, COMMANDS, DRAW, RENDER, MASK, CACHE, GPU_NOISE, AIM, SURFACE }
    private static final Op[] kinds = Op.values();
    private static final long[] maximum=ENABLED?new long[kinds.length]:null;
    private static final long[] frameWork = ENABLED ? new long[kinds.length] : null;
    private static final long[] slowFrameWork = ENABLED ? new long[kinds.length] : null;
    private static final long[] slowFramesAbove3ms = ENABLED ? new long[kinds.length] : null;
    private static final long[] durations=ENABLED?new long[64]:null,times=ENABLED?new long[64]:null;
    private static final Op[] operations=ENABLED?new Op[64]:null;
    private static int next,count;
    private static long frameStart, slowFrames;
    static long begin(){return ENABLED?System.nanoTime():0;}
    static void reset(){
        if(!ENABLED)return;
        Arrays.fill(maximum,0);
        Arrays.fill(operations,null);
        Arrays.fill(slowFrameWork,0);
        Arrays.fill(slowFramesAbove3ms,0);
        next=count=0;
        frameStart=slowFrames=0;
    }
    static void startFrame(){
        if(!ENABLED || LodLoading.turbo())return;
        Arrays.fill(frameWork,0);
        frameStart=System.nanoTime();
    }
    static void finishFrame(){
        if(!ENABLED || frameStart==0)return;
        long duration=System.nanoTime()-frameStart;
        frameStart=0;
        if(duration<=10_000_000L || LodLoading.turbo())return;
        ++slowFrames;
        for(int i=0;i<frameWork.length;++i){
            slowFrameWork[i]+=frameWork[i];
            if(frameWork[i]>=3_000_000L)++slowFramesAbove3ms[i];
        }
    }
    static void end(Op operation,long start){
        if(!ENABLED)return;
        long elapsed=System.nanoTime()-start;
        maximum[operation.ordinal()]=Math.max(maximum[operation.ordinal()],elapsed);
        if(frameStart!=0)frameWork[operation.ordinal()]+=elapsed;
        if(elapsed>=5_000_000L){
            durations[next]=elapsed;times[next]=System.currentTimeMillis();operations[next]=operation;
            next=(next+1)&63;count=Math.min(64,count+1);
        }
    }
    /** Inclusive wall time. Nested operations overlap and must not be summed. */
    static void frameCosts(StringBuilder csv,boolean heading){
        if(!ENABLED)return;
        for(Op op:kinds){
            csv.append(',');
            if(heading)csv.append(op.name());
            else csv.append(frameWork[op.ordinal()]/1000);
        }
    }
    static Map<String,Object> snapshot(){
        Map<String,Object> result=new LinkedHashMap<>(),maxima=new LinkedHashMap<>(),slow=new LinkedHashMap<>();
        result.put("definition","Inclusive client-thread wall intervals, including waits/preemption; nested operations overlap; not CPU usage or GPU timing");
        for(Op op:kinds){
            int i=op.ordinal();
            maxima.put(op.name(),maximum[i]/1e6);
            slow.put(op.name(),List.of(slowFramesAbove3ms[i],slowFrameWork[i]/1e6));
        }
        result.put("maximumMillis",maxima);
        result.put("uncappedFramesAbove10ms",slowFrames);
        result.put("slowFrameOperations",slow);
        result.put("slowFrameOperationUnits","frames with at least 3 ms in operation, cumulative wall ms in operation");
        List<Map<String,Object>> events=new ArrayList<>();
        for(int i=0;i<count;++i){
            int at=(next-count+i+64)&63;Map<String,Object> event=new LinkedHashMap<>();
            event.put("operation",operations[at].name());event.put("wallMillis",durations[at]/1e6);event.put("endedUtcMillis",times[at]);events.add(event);
        }
        result.put("lastIntervalsAbove5ms",events);return result;
    }
    private LodWorkTrace(){}
}

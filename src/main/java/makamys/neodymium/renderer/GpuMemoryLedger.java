package makamys.neodymium.renderer;

import java.util.LinkedHashMap;
import java.util.Map;

/** GL-thread allocation accounting, including allocate-before-retire overlap. No GL queries. */
public final class GpuMemoryLedger {
    public enum Kind { NATIVE_VERTEX, LOD_VERTEX, NATIVE_COPY, LOD_COMPUTE }
    private static final long[] bytes=new long[Kind.values().length];
    private static long BUDGET_BYTES=Math.max(64,Math.min(16384,Integer.getInteger("neodymium.gpuBudgetMiB",3072)))*1048576L;
    public static void configure(int mib){BUDGET_BYTES=Math.max(64,Math.min(16384,Integer.getInteger("neodymium.gpuBudgetMiB",mib==0?3072:mib)))*1048576L;}
    private static long peak,copiedBytes,copyCalls,maxCopyWallNanos,accountingErrors,retiringBytes,budgetDeferrals;
    public static long budgetBytes(){return BUDGET_BYTES;}
    public static long availableBytes(){long total=0;for(long n:bytes)total+=n;return Math.max(0,BUDGET_BYTES-total);}
    public static boolean reserve(Kind kind,long count){
        if(count<0)throw new IllegalArgumentException("Negative GPU allocation");
        long total=0;for(long n:bytes)total+=n;
        if(count>BUDGET_BYTES-total){++budgetDeferrals;return false;}
        change(kind,count);return true;
    }
    public static void retiring(long count){retiringBytes+=count;}
    public static void retired(Kind kind,long count){
        retiringBytes-=count;if(retiringBytes<0){++accountingErrors;retiringBytes=0;}
        change(kind,-count);
    }
    public static void change(Kind kind,long delta){
        int i=kind.ordinal();long value=bytes[i]+delta;
        if(value<0){++accountingErrors;value=0;}
        bytes[i]=value;long total=0;for(long n:bytes)total+=n;peak=Math.max(peak,total);
    }
    public static void copied(long count,long wallNanos){
        if(count<=0)return;copiedBytes+=count;++copyCalls;maxCopyWallNanos=Math.max(maxCopyWallNanos,wallNanos);
    }
    public static Map<String,Object> snapshot(){
        Map<String,Object> result=new LinkedHashMap<>();long total=0;
        for(Kind kind:Kind.values()){result.put(kind.name(),bytes[kind.ordinal()]);total+=bytes[kind.ordinal()];}
        result.put("currentBytes",total);result.put("peakBytesIncludingResizeOverlap",peak);
        result.put("copiedBytes",copiedBytes);result.put("copyCalls",copyCalls);result.put("maxCopyWallMicros",maxCopyWallNanos/1000d);
        result.put("accountingErrors",accountingErrors);
        result.put("budgetBytes",BUDGET_BYTES);result.put("budgetDeferrals",budgetDeferrals);result.put("retiringBytes",retiringBytes);
        result.put("definition","Native/LOD vertex, native copy and LOD compute storage reservations, including replacement overlap and deleted buffers until GPU fences complete. Default budget 3072 MiB, configurable with neodymium.gpuBudgetMiB. Excludes textures, indices, draw commands and driver overhead; compare OS residency separately. Copy intervals are wall time, not GPU timestamps.");
        return result;
    }
    private GpuMemoryLedger(){}
}

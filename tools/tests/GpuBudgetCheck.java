package makamys.neodymium.renderer;
import java.util.*;

/** Admission oracle: retired-but-in-flight bytes must still consume the shared budget. */
public class GpuBudgetCheck {
    static final long M=1048576L;
    static long number(String name){return ((Number)GpuMemoryLedger.snapshot().get(name)).longValue();}
    public static void main(String[] args){
        if(number("budgetBytes")!=64*M)throw new AssertionError("Run with -Dneodymium.gpuBudgetMiB=64");
        GpuMemoryLedger.Kind lod=GpuMemoryLedger.Kind.LOD_VERTEX,nativeKind=GpuMemoryLedger.Kind.NATIVE_VERTEX;
        if(!GpuMemoryLedger.reserve(lod,48*M)||GpuMemoryLedger.reserve(nativeKind,32*M))throw new AssertionError("Shared overlap budget ignored");
        GpuMemoryLedger.retiring(48*M);
        if(GpuMemoryLedger.reserve(nativeKind,32*M)||number("retiringBytes")!=48*M)throw new AssertionError("Deleted in-flight storage released early");
        GpuMemoryLedger.retired(lod,48*M);
        if(!GpuMemoryLedger.reserve(nativeKind,32*M))throw new AssertionError("Completed retirement did not release admission");
        GpuMemoryLedger.change(nativeKind,-32*M);
        int kinds=GpuMemoryLedger.Kind.values().length;
        Random random=new Random(0x627564676574L);long[] active=new long[kinds],pending=new long[kinds];long peak=48*M,denied=2;
        for(int i=0;i<50000;++i){
            int k=random.nextInt(kinds),op=random.nextInt(3);GpuMemoryLedger.Kind kind=GpuMemoryLedger.Kind.values()[k];
            long total=Arrays.stream(active).sum()+Arrays.stream(pending).sum();
            if(op==0){
                long count=(1+random.nextInt(80))*M;boolean allowed=count<=64*M-total;
                if(GpuMemoryLedger.reserve(kind,count)!=allowed)throw new AssertionError("Budget admission differs from oracle");
                if(allowed)active[k]+=count;else ++denied;
            }else if(op==1){
                long count=Math.min(active[k],random.nextInt(40)*M);active[k]-=count;pending[k]+=count;GpuMemoryLedger.retiring(count);
            }else{
                long count=Math.min(pending[k],random.nextInt(40)*M);pending[k]-=count;GpuMemoryLedger.retired(kind,count);
            }
            total=Arrays.stream(active).sum()+Arrays.stream(pending).sum();peak=Math.max(peak,total);
            if(number("currentBytes")!=total||number("retiringBytes")!=Arrays.stream(pending).sum()||number("peakBytesIncludingResizeOverlap")!=peak||number("budgetDeferrals")!=denied)
                throw new AssertionError("Reservation/retirement accounting differs from oracle");
        }
        for(int k=0;k<kinds;++k){GpuMemoryLedger.Kind kind=GpuMemoryLedger.Kind.values()[k];GpuMemoryLedger.change(kind,-active[k]);GpuMemoryLedger.retired(kind,pending[k]);}
        if(number("currentBytes")!=0||number("retiringBytes")!=0||number("accountingErrors")!=0)throw new AssertionError("Budget did not retire cleanly");
        System.out.println("PASS: 50000 admissions/retirements preserve 64 MiB shared cap and in-flight overlap; rejected requests do not mutate reservations; final bytes zero");
    }
}

package makamys.neodymium.renderer;
import java.util.*;

/** Allocation/retirement overlap oracle; no driver or GL context required. */
public class GpuMemoryLedgerCheck {
    public static void main(String[] args){
        int kinds=GpuMemoryLedger.Kind.values().length;
        Random random=new Random(0x6d656d6f727970L);long[] expected=new long[kinds];long peak=0;
        for(int i=0;i<10000;++i){int kind=random.nextInt(kinds);long delta=random.nextBoolean()?random.nextInt(64)*1048576L:-Math.min(expected[kind],random.nextInt(64)*1048576L);
            expected[kind]+=delta;GpuMemoryLedger.change(GpuMemoryLedger.Kind.values()[kind],delta);
            long total=Arrays.stream(expected).sum();peak=Math.max(peak,total);Map<String,Object> actual=GpuMemoryLedger.snapshot();
            if(((Number)actual.get("currentBytes")).longValue()!=total||((Number)actual.get("peakBytesIncludingResizeOverlap")).longValue()!=peak)throw new AssertionError("Allocation overlap lost");
        }
        for(int kind=0;kind<kinds;++kind)GpuMemoryLedger.change(GpuMemoryLedger.Kind.values()[kind],-expected[kind]);
        GpuMemoryLedger.copied(1234,1000);GpuMemoryLedger.copied(4321,2000);Map<String,Object> result=GpuMemoryLedger.snapshot();
        if(((Number)result.get("currentBytes")).longValue()!=0||((Number)result.get("accountingErrors")).longValue()!=0||((Number)result.get("copiedBytes")).longValue()!=5555)throw new AssertionError("Retirement/copy accounting mismatch");
        System.out.println("PASS: 10000 allocation/retirement events preserve current and transient peak bytes; all allocations retire to zero");
    }
}

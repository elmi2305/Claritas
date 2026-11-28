package makamys.neodymium.lod;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** Successful server/worker comparisons belong to one world epoch and one sampling level. */
final class LodSparseValidation {
    final int epoch;
    volatile boolean rawWorkerFailed;
    private final AtomicIntegerArray passed=new AtomicIntegerArray(5);
    private final AtomicIntegerArray scheduled=new AtomicIntegerArray(5);
    LodSparseValidation(int epoch){this.epoch=epoch;}
    void passed(int level){passed.incrementAndGet(level);}
    boolean reserveComparison(int level,int required){
        int limit=Math.max(0,Math.min(4,required)),before;
        do{before=scheduled.get(level);if(before>=limit)return false;}
        while(!scheduled.compareAndSet(level,before,before+1));return true;
    }
    void cancelComparison(int level){scheduled.decrementAndGet(level);}
    boolean allows(int requestEpoch,int level,int required){
        return requestEpoch==epoch&&level>=0&&level<5&&passed.get(level)>=Math.max(0,Math.min(4,required));
    }
    int[] snapshot(){int[] out=new int[5];for(int i=0;i<out.length;i++)out[i]=passed.get(i);return out;}
}

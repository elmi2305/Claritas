package makamys.neodymium.lod;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Check exclusive readback ownership during the GL-thread to worker handoff. */
public final class LodNoiseReadbackPoolCheck {
    public static void main(String[] args) throws Exception {
        ExecutorService workers=Executors.newFixedThreadPool(4);
        try {
            LodGpuNoise.ReadbackPool pool=new LodGpuNoise.ReadbackPool(2,80*52);
            LodGpuNoise.ReadbackBatch batch=pool.tryBorrow();
            LodGpuNoise.ReadbackBatch publisher=pool.tryBorrow();
            if(batch==publisher || pool.tryBorrow()!=null)throw new AssertionError("Exceeded capacity");
            CountDownLatch release=new CountDownLatch(1);
            Future<?>[] completions=new Future<?>[80];
            for(int i=0;i<completions.length;++i){
                int offset=i*52;
                batch.values[offset]=offset;
                batch.retain();
                completions[i]=workers.submit(()->{
                    try{
                        release.await();
                        if(batch.values[offset]!=offset)throw new AssertionError("Overwrote active slice");
                        return null;
                    }finally{batch.release();}
                });
            }
            batch.release();
            if(pool.tryBorrow()!=null)throw new AssertionError("Reused storage with active readers");
            release.countDown();
            for(Future<?> completion:completions)completion.get();
            if(pool.tryBorrow()!=batch || pool.tryBorrow()!=null)throw new AssertionError("Reused active publisher");
            publisher.release();
            if(pool.tryBorrow()!=publisher)throw new AssertionError("Did not reuse released publisher");
            publisher.release();
            batch.release();
        }finally{workers.shutdownNow();}
        System.out.println("PASS: batch readback slices remain reserved for readers and release within bounded capacity");
    }
}

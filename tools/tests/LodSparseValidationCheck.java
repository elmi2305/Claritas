package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.concurrent.*;
import makamys.neodymium.config.Config;

/** Validated coarse output must not authorize finer levels or a later world epoch. */
public class LodSparseValidationCheck {
    static void require(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception{
        LodSparseValidation old=new LodSparseValidation(7),current=new LodSparseValidation(8);
        for(int i=0;i<4;i++)require(old.reserveComparison(4,4),"Reference comparison not reserved");
        require(!old.reserveComparison(4,4),"Unbounded reference comparisons");old.cancelComparison(4);
        require(old.reserveComparison(4,4)&&current.reserveComparison(4,4),"Saturated dispatch or epoch change lost validation reservation");
        for(int i=0;i<4;i++)old.passed(4);
        require(old.allows(7,4,4),"Validated level not admitted");
        require(!old.allows(7,2,4)&&!old.allows(8,4,4)&&!current.allows(8,4,4),"Level/world validation escaped its owner");
        LodVisitedRegions visited = new LodVisitedRegions();
        require(!visited.mightHaveLoaded(-1, -1), "A new provider started with visited regions");
        visited.markLoaded(-1, -1);
        require(visited.mightHaveLoaded(-32, -32), "A signed Anvil region lost its visit");
        require(!new LodVisitedRegions().mightHaveLoaded(-1, -1), "A visit escaped its world provider");
        CountDownLatch begin=new CountDownLatch(1);ExecutorService workers=Executors.newFixedThreadPool(4);Future<?>[] tasks=new Future<?>[4];
        try{
            for (int n = 0; n < 4; n++) {
                int row = n * 32;
                tasks[n] = workers.submit(() -> {
                    try { begin.await(); }
                    catch (InterruptedException e) { throw new RuntimeException(e); }
                    for (int i = 0; i < 10000; ++i) {
                        old.passed(2);
                        visited.markLoaded(-i * 32, row);
                    }
                });
            }
            begin.countDown();for(Future<?> task:tasks)task.get(10,TimeUnit.SECONDS);
            require(old.snapshot()[2]==40000,"Concurrent worker comparisons were lost");
            require(!current.allows(8,2,4),"Late old-world workers validated the replacement world");
            for (int n = 0; n < 4; ++n) for (int i = 0; i < 10000; ++i)
                require(visited.mightHaveLoaded(-i * 32 + 31, n * 32 + 31), "A concurrent visit was lost");
        }finally{workers.shutdownNow();}
        require(current.allows(8,2,0)&&!current.allows(7,2,0)&&!current.allows(8,-1,0),"Disabled-check policy lost epoch/level guards");
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);Object unsafe=f.get(null);
        LodManager manager=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(unsafe,LodManager.class);
        Field height=LodManager.class.getDeclaredField("generationHeight");height.setAccessible(true);
        height.setDouble(manager,68.62);require(LodGenerator.sparseLimit(manager)==256&&manager.generationQueueLimit()==192,"Surface admission changed");
        height.setDouble(manager,65536);require(LodGenerator.sparseLimit(manager)==1024&&manager.generationQueueLimit()==1024,"Sky worker batches remain server-tick limited");
        require(manager.sparseAtLevel(2)&&!manager.sparseAtLevel(1),"Fine native samples changed source policy");
        require(LodGenerator.speedupGpuAdmissionLimit(256,4)==192,"Speedup surface policy did not reserve a CPU share");
        require(LodGenerator.speedupGpuAdmissionLimit(1024,8)==896,"Speedup sky policy overcommitted CPU work");
        require(LodGenerator.speedupGpuAdmissionLimit(256,1)==256,"Single worker was limited");
        checkLateVisit(manager);
        Config.lodLoadingSpeed=2;
        checkStagedVisit(manager);
        for(int speed:new int[]{LodLoading.ZOOM_BURST,LodLoading.ZOOM_PRIORITY}){
            Config.lodLoadingSpeed=speed;
            manager.updateZoomDispatch(1,1,0,175,0,true);
            manager.updateZoomDispatch(500_000_001L,1,0,175,0,true);
            checkStagedVisit(manager);
            manager.updateZoomDispatch(500_000_002L,1,0,175,0,false);
        }
        System.out.println("PASS: epoch and level validation, bounded sparse admission, signed-region visits, and native visit retries before and after generation");
    }

    private static void checkLateVisit(LodManager manager) throws Exception {
        int x = -5, z = -11, level = 4;
        long key = LodMath.chunkKey(x, z);
        LodLongSet leaves = new LodLongSet();
        leaves.add(LodMath.tileKey(level, x >> level, z >> level));
        set(manager, "generationLeaves", leaves);
        LodLongMap<Long> requested = new LodLongMap<>();
        requested.put(key, 1L);
        set(manager, "requested", requested);
        LodFirstArrivals pending = new LodFirstArrivals();
        set(manager, "mainQueue", pending);
        LodVisitedRegions guard = new LodVisitedRegions();
        manager.offerSample(LodSample.borrowSparse(x, z), key, manager.worldEpoch(), guard);
        guard.markLoaded(-32, -32);
        // Applying the original seed sample would touch the uninitialized store.
        pending.poll().run();
        require(!requested.containsKey(key), "A visited region did not retry its saved/native lookup");
        // A contact which wins priority must still run the same late-visit
        // guard. Reaching the deliberately uninitialized store is a failure.
        LodTile first=new LodTile(0,x,z);
        LodLongSet hits=new LodLongSet();hits.add(first.key);
        set(manager,"aimPlan",new LodHorizonFocus.Plan(java.util.List.of(first),hits,System.nanoTime()+1_000_000_000L));
        requested.put(key,1L);
        guard=new LodVisitedRegions();
        pending.add(()->{});
        manager.offerSample(new LodSample(x,z,LodSample.SOURCE_GENERATED),key,manager.worldEpoch(),guard);
        guard.markLoaded(x,z);
        pending.poll().run();
        require(pending.delivered()==1&&!requested.containsKey(key)&&pending.size()==1,"priority skipped late visit");
        pending.poll().run();
        set(manager,"aimPlan",null);
    }

    private static void checkStagedVisit(LodManager manager) throws Exception {
        int x = -205, z = -311, level = 4, epoch = manager.worldEpoch();
        long key = LodMath.chunkKey(x, z);
        LodLongSet leaves = new LodLongSet();
        leaves.add(LodMath.tileKey(level, x >> level, z >> level));
        set(manager, "generationLeaves", leaves);
        set(manager, "generationHeight", 68.62);
        LodLongMap<Long> requested = new LodLongMap<>();
        requested.put(key, 1L);
        set(manager, "requested", requested);
        LodFirstArrivals pending = new LodFirstArrivals();
        set(manager, "mainQueue", pending);

        LodVisitedRegions guard = new LodVisitedRegions();
        Field session = LodGenerator.class.getDeclaredField("sparseSession");
        session.setAccessible(true);
        Constructor<?> constructor = session.getType().getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        session.set(null, constructor.newInstance(manager, epoch, 0L, null, 0, 0, guard));
        Field validation = LodGenerator.class.getDeclaredField("sparseValidation");
        validation.setAccessible(true);
        LodSparseValidation checked = new LodSparseValidation(epoch);
        for (int i = 0; i < Config.lodValidateSurfaceSamples; ++i) checked.passed(level);
        validation.set(null, checked);

        LodGenerator.sparseOutstanding.set(LodGenerator.sparseLimit(manager));
        require(!LodGenerator.tryIndexedSeed(key, epoch) && LodGenerator.queued.get() == 0
                        && LodGenerator.checkedSparsePending() == 0,
                "An indexed request that could not start created a second queue entry");
        LodGenerator.enqueue(key, epoch);
        require(LodGenerator.checkedSparsePending() == 1 && LodGenerator.queued.get() == 1,
                "A validated absent region did not wait for a worker");
        guard.markLoaded(x, z);
        Method release = LodGenerator.class.getDeclaredMethod("releaseWorker");
        release.setAccessible(true);
        release.invoke(null);
        require(LodGenerator.checkedSparsePending() == 0 && LodGenerator.queued.get() == 0,
                "A newly visited region remained in the generation queues");
        pending.poll().run();
        require(!requested.containsKey(key), "A staged seed request skipped its saved/native retry");
        LodGenerator.sparseOutstanding.set(0);
        require(!LodGenerator.tryIndexedSeed(key, epoch), "Indexed admission raced past an existing native visit");
        require(!LodGenerator.tryIndexedSeed(key, epoch - 1), "Retired epoch received an indexed dispatch");
        LodGenerator.enqueue(key, epoch - 1);
        require(LodGenerator.queued.get() == 0, "A stale world enqueued new generation");
    }

    private static void set(LodManager manager, String name, Object value) throws Exception {
        Field field = LodManager.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(manager, value);
    }
}

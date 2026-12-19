/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import net.minecraft.server.MinecraftServer;
import net.minecraft.src.*;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Produces LOD samples for unexplored terrain. Live chunks are read on the integrated server.
 * Isolated seed workers own their noise generators, biome layers and thread-local IntCache.
 * They never access a mutable world. Results
 * are immutable after publication and applied on the client. No world chunks are registered/saved.
 */
public final class LodGenerator {
    private static final ConcurrentLinkedDeque<long[]> queue = new ConcurrentLinkedDeque<>();
    private static final ArrayDeque<CheckedSparseRequest> checkedSparse = new ArrayDeque<>();
    private static volatile int checkedSparsePending;
    static final AtomicLong checkedSparseDispatched = new AtomicLong();
    static final AtomicInteger queued = new AtomicInteger();
    static final AtomicLong generated = new AtomicLong();
    static final AtomicLong generationNanos = new AtomicLong();

    /** Requests from older sessions are dropped. */
    static volatile int epoch;
    static volatile LodManager target;

    private static WorldServer generatorWorld;
    private static IChunkProvider generator;
    private static ChunkProviderGenerate fastGenerator;
    private static FlatGeneratorInfo flatPreset;
    private static final byte[] biomeIds = new byte[256];
    private static final RawTerrain serverRaw = new RawTerrain(true);
    private static final short[] surfaceHeights=new short[256];
    private static final boolean[] surfaceThin=new boolean[256];
    public static volatile long surfaceSamples,surfaceFallbacks,surfaceValidatedColumns,surfaceMismatches;
    public static volatile boolean surfaceDisabled;
    public static final AtomicLong sparseSamples=new AtomicLong();
    static final AtomicInteger sparseOutstanding=new AtomicInteger();
    private static final AtomicInteger rawOutstanding = new AtomicInteger();
    private static final AtomicInteger gpuOutstanding = new AtomicInteger();
    public static final AtomicLong isolatedRawSamples = new AtomicLong();
    public static final AtomicLong isolatedRawMismatches = new AtomicLong();
    static final AtomicLong cpuBackpressureSamples = new AtomicLong();
    private static final int RAW_VALIDATION_SLOT = 0;
    public static final int densityThreads=Math.max(1,Math.min(4,Integer.getInteger("neodymium.lod.densityThreads",Runtime.getRuntime().availableProcessors()/3)));
    private static final int MAX_SPARSE_OUTSTANDING=256;
    static int sparseLimit(LodManager manager){return manager.highAltitude()?1024:manager.hasActiveAim()?512:MAX_SPARSE_OUTSTANDING;}
    private static int rawLimit(LodManager manager){
        int workers=workerCount();
        return LodGpuNoise.available()&&manager.hasActiveAim()?Math.max(256,workers*48):Math.max(32,workers*6);
    }
    static int gpuOutstanding(){return gpuOutstanding.get();}
    private static final java.util.concurrent.ThreadPoolExecutor sparseWorkers=(java.util.concurrent.ThreadPoolExecutor)Executors.newFixedThreadPool(densityThreads,r->{Thread th=new Thread(r,"LOD density sampler");th.setDaemon(true);return th;});
    public static int workerCount(){return sparseWorkers.getCorePoolSize();}
    static int activeWorkers(){return sparseWorkers.getActiveCount();}
    public static void applyWorkerCount(){
        int cores=Runtime.getRuntime().availableProcessors();
        int normal=Config.lodThreads>0?Config.lodThreads:densityThreads;
        boolean boosted=LodLoading.turbo()||(Config.lodThreads<=0&&Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY);
        int count=LodLoading.turbo()?Math.max(normal,Math.min(8,cores/2))
                :boosted?Math.max(normal,Math.min(6,cores/2)):normal;
        if(count>sparseWorkers.getMaximumPoolSize()){sparseWorkers.setMaximumPoolSize(count);sparseWorkers.setCorePoolSize(count);}
        else {sparseWorkers.setCorePoolSize(count);sparseWorkers.setMaximumPoolSize(count);}
    }
    public static final AtomicLong directSparseSamples=new AtomicLong();
    static final AtomicLong directFineSparseSamples = new AtomicLong();
    public static final AtomicLong tileBatchSamples = new AtomicLong();
    public static final AtomicLong gpuRawSamples = new AtomicLong();
    public static final AtomicLong gpuRawFallbacks = new AtomicLong();
    private static final AtomicInteger gpuRawChecks = new AtomicInteger();
    private static final AtomicInteger gpuRawApproved = new AtomicInteger();
    private static volatile boolean gpuRawDisabled;
    private static volatile SparseSession sparseSession;
    private static volatile LodSparseValidation sparseValidation=new LodSparseValidation(0);
    public static int[] isolatedLevels(){return sparseValidation.snapshot();}
    /** Published on the server only; workers never consult the mutable server world. */
    private record SparseSession(LodManager manager,int epoch,long seed,WorldType type,int playerX,int playerZ,
                                 LodVisitedRegions visitedRegions) {}
    private record CheckedSparseRequest(SparseSession session, long key, int level, LodVisitedRegions unvisited) {}
    private static final ThreadLocal<SeedContext> SEED_CONTEXT=new ThreadLocal<>();
    public static final AtomicLong isolationSamples=new AtomicLong(),isolationMismatches=new AtomicLong();
    private static volatile boolean sparseWorkerFailed;
    private static volatile java.util.concurrent.atomic.AtomicIntegerArray gpuChecks=new java.util.concurrent.atomic.AtomicIntegerArray(5);
    private static volatile java.util.concurrent.atomic.AtomicIntegerArray gpuApproved=new java.util.concurrent.atomic.AtomicIntegerArray(5);
    public static final AtomicLong gpuValidated=new AtomicLong(),gpuMismatches=new AtomicLong(),gpuRawDifferences=new AtomicLong();
    private static final boolean VERIFY_GPU=Boolean.getBoolean("neodymium.lod.verifyGpuNoise");
    private static final class SeedContext {
        final int epoch;
        final ChunkProviderGenerate generator;
        final WorldChunkManager biomes;
        RawTerrain raw;

        SeedContext(int epoch, long seed, WorldType type) {
            this.epoch = epoch;
            generator = new ChunkProviderGenerate(null, seed, false);
            biomes = new WorldChunkManager(seed, type);
            ((LodHooks.Generator) generator).setLodBiomeManager(biomes);
        }
    }

    private LodGenerator() {}

    static void enqueue(long chunkKey, int requestEpoch) {
        if (requestEpoch != epoch) return;
        if (!trySparseAfterMiss(chunkKey, requestEpoch, true)) enqueueForServer(chunkKey, requestEpoch);
    }

    /** The index proved absence without I/O. Claim only an immediate worker slot. */
    static boolean tryIndexedSeed(long key, int requestEpoch) {
        return trySparseAfterMiss(key, requestEpoch, false);
    }

    /** Dispatch an entire unvisited coarse tile (L3+) as one batched GPU job.
     *  Returns 0 = ineligible (caller may fall back), 1 = temporarily backpressured (retry later), 2 = dispatched. */
    static int tryTileBatch(LodManager manager, LodTile tile, int requestEpoch, LodVisitedRegions unvisited) {
        SparseSession session = sparseSession;
        if (session == null || session.epoch != requestEpoch || requestEpoch != epoch
                || sparseWorkerFailed || !Config.lodSurfaceGenerator || !LodGpuNoise.available()
                || tile.level < 3 || tile.worldEdge) return 0;
        int sparseLevel = Math.min(4, tile.level);
        if (!sparseValidation.allows(requestEpoch, sparseLevel, Config.lodValidateSurfaceSamples)
                || gpuApproved.get(sparseLevel) == 0) return 0;
        int spanChunks = 1 << tile.level;
        int minCx = tile.tx << tile.level, maxCx = minCx + spanChunks - 1;
        int minCz = tile.tz << tile.level, maxCz = minCz + spanChunks - 1;
        int dx = session.playerX < minCx ? minCx - session.playerX : session.playerX > maxCx ? session.playerX - maxCx : 0;
        int dz = session.playerZ < minCz ? minCz - session.playerZ : session.playerZ > maxCz ? session.playerZ - maxCz : 0;
        if (Math.max(dx, dz) <= 64) return 0;
        if (!admitWorker(manager)) return 1;
        byte[] missing = new byte[LodMath.CELL_COUNT];
        int count = 0;
        for (int ci = 0; ci < LodMath.CELL_COUNT; ++ci) {
            if ((tile.flags[ci] & LodTile.CENTER) == 0) missing[count++] = (byte) ci;
        }
        if (count == 0) { releaseWorker(); return 1; }
        long tKey = tile.key;
        int level = tile.level, tx = tile.tx, tz = tile.tz;
        long seed = session.seed;
        WorldType type = session.type;
        int missingCount = count;
        Runnable task = () -> {
            long begin = System.nanoTime();
            boolean asynchronous = false, gpuAdmitted = false;
            try {
                if (requestEpoch != epoch) return;
                if (unvisited != null && !manager.tileUnvisited(level, tx, tz)) {
                    manager.cancelTileBatch(tKey, requestEpoch);
                    return;
                }
                SeedContext context = seedContext(requestEpoch, seed, type);
                LodNoiseModel model = ((LodHooks.Generator) context.generator).lodNoiseModel(seed);
                gpuAdmitted = LodGpuNoise.available() && admitGpu(manager);
                if (!gpuAdmitted) {
                    manager.cancelTileBatch(tKey, requestEpoch);
                    return;
                }
                LodTileBatch batch = new LodTileBatch(context.biomes, model, level, tx, tz, missing, missingCount);
                LodGpuNoise.submit(requestEpoch, batch, (readback, offset, error) -> {
                    Runnable finish = () -> {
                        try {
                            if (requestEpoch != epoch) return;
                            if (error != null || LodGpuNoise.failed()) {
                                manager.cancelTileBatch(tKey, requestEpoch);
                                return;
                            }
                            LodTileBatch.Result result = batch.finish(readback.values, offset);
                            if (result == null) {
                                manager.cancelTileBatch(tKey, requestEpoch);
                                return;
                            }
                            tileBatchSamples.addAndGet(missingCount);
                            sparseSamples.addAndGet(missingCount);
                            generated.addAndGet(missingCount);
                            generationNanos.addAndGet(System.nanoTime() - begin);
                            manager.offerTileBatch(result, tKey, requestEpoch, unvisited);
                        } catch (Throwable failure) {
                            failure.printStackTrace();
                            manager.cancelTileBatch(tKey, requestEpoch);
                        } finally {
                            finishGpuAdmission(readback);
                        }
                    };
                    try {
                        sparseWorkers.execute(finish);
                    } catch (RejectedExecutionException failure) {
                        finishGpuAdmission(readback);
                        manager.cancelTileBatch(tKey, requestEpoch);
                    }
                });
                asynchronous = true;
            } catch (Throwable failure) {
                failure.printStackTrace();
                manager.cancelTileBatch(tKey, requestEpoch);
            } finally {
                if (!asynchronous) {
                    if (gpuAdmitted) gpuOutstanding.decrementAndGet();
                    releaseWorker();
                }
            }
        };
        try {
            sparseWorkers.execute(task);
            return 2;
        } catch (RejectedExecutionException rejected) {
            releaseWorker();
            return 1;
        }
    }

    private static boolean trySparseAfterMiss(long key, int requestEpoch, boolean allowWorkerQueue) {
        SparseSession session = sparseSession;
        // During a stationary zoom boost, feed validated disk misses to
        // the same bounded queue as Fast loading, without raising frame budgets.
        boolean fast = LodLoading.turbo() || Config.lodLoadingSpeed == 2
                || session!=null && (session.manager.directZoomSamples()
                    || session.manager.aimedSource(LodMath.chunkKeyX(key),LodMath.chunkKeyZ(key)));
        boolean canQueue = fast && allowWorkerQueue;
        if (session == null || session.epoch != requestEpoch || requestEpoch != epoch
                || sparseWorkerFailed || !Config.lodSurfaceGenerator) return false;
        int cx = LodMath.chunkKeyX(key), cz = LodMath.chunkKeyZ(key);
        int level = session.manager.generationLevel(cx, cz);
        if (level < 0) return false;
        if (Math.max(Math.abs((long)cx - session.playerX), Math.abs((long)cz - session.playerZ)) <= 64
                || session.visitedRegions.mightHaveLoaded(cx, cz)) return false;

        // Direct unvisited L0/L1/L2 generation (GPU noise + fast surface extraction):
        // bypasses the 20Hz server tick and 16-chunk cap once validated.
        if (!session.manager.sparseAtLevel(level)) {
            if (!sparseValidation.rawWorkerFailed
                    && sparseValidation.allows(requestEpoch, RAW_VALIDATION_SLOT, Config.lodValidateSurfaceSamples)
                    && dispatchDirectRaw(session, key, cx, cz, session.visitedRegions)) {
                return true;
            }
            return false;
        }

        if (checkedSparsePending != 0 && !canQueue) return false;
        if (!allowWorkerQueue && sparseOutstanding.get() >= sparseLimit(session.manager)) return false;

        int sparseLevel = Math.min(4, level);
        boolean direct = level >= 5 || fast && session.manager.sparseAtLevel(level);
        // A native visit can still occur before the worker publishes. Pass
        // the visit marker through generation and client application.
        if (!direct || !sparseValidation.allows(requestEpoch, sparseLevel, Config.lodValidateSurfaceSamples)) return false;

        if (checkedSparsePending == 0 && dispatchSparse(session, key, sparseLevel, null, session.visitedRegions)) {
            recordDirectSparse(level);
            return true;
        }
        return canQueue && queueCheckedSparse(new CheckedSparseRequest(session, key, level, session.visitedRegions));
    }

    /** Direct unvisited L0/L1/L2 worker dispatch using GPU density noise when available. */
    private static boolean dispatchDirectRaw(SparseSession session, long key, int cx, int cz, LodVisitedRegions unvisited) {
        LodManager manager = session.manager;
        int requestEpoch = session.epoch;
        if (rawOutstanding.get() >= rawLimit(manager) || !admitWorker(manager)) return false;
        long seed = session.seed;
        WorldType type = session.type;
        LodSparseValidation validation = sparseValidation;
        rawOutstanding.incrementAndGet();
        LodAimTrace.Sample trace = LodWorkTrace.ENABLED ? LodAimTrace.sample(key) : null;
        if (trace != null) trace.rawDispatch = trace.time();
        Runnable task = () -> {
            long start = System.nanoTime();
            if (trace != null) trace.rawStart = trace.time();
            boolean asynchronous = false, gpuAdmitted = false;
            try {
                if (requestEpoch != epoch) return;
                if (unvisited != null && unvisited.mightHaveLoaded(cx, cz)) {
                    manager.cancelSample(key, requestEpoch);
                    return;
                }
                if (manager.generationLevel(cx, cz) < 0) {
                    manager.cancelSample(key, requestEpoch);
                    return;
                }
                if (validation.rawWorkerFailed) {
                    enqueueForServer(key, requestEpoch);
                    return;
                }
                SeedContext context = seedContext(requestEpoch, seed, type);
                boolean gpuEligible = !gpuRawDisabled && LodGpuNoise.available()
                        && (gpuRawChecks.get() < 4 || gpuRawApproved.get() != 0);
                gpuAdmitted = gpuEligible && admitGpu(manager);
                if (gpuAdmitted) {
                    LodNoiseModel model = ((LodHooks.Generator) context.generator).lodNoiseModel(seed);
                    LodRawTerrain terrain = new LodRawTerrain(context.biomes, model, cx, cz);
                    boolean verify = VERIFY_GPU || gpuRawChecks.getAndIncrement() < 4;
                    if (trace != null) trace.gpu = trace.time();
                    LodGpuNoise.submit(requestEpoch, terrain, (batch, offset, error) -> {
                        if (trace != null) trace.callback = trace.time();
                        Runnable finish = () -> {
                            if (trace != null) trace.finish = trace.time();
                            try {
                                if (requestEpoch != epoch) return;
                                SeedContext ctx = seedContext(requestEpoch, seed, type);
                                LodSample sample = null;
                                if (error == null && !LodGpuNoise.failed()) {
                                    sample = terrain.finish(batch.values, offset, ((LodHooks.Generator) ctx.generator).lodStoneNoise());
                                }
                                if (sample == null) {
                                    gpuRawFallbacks.incrementAndGet();
                                    if (ctx.raw == null) ctx.raw = new RawTerrain(false);
                                    sample = ctx.raw.sample(ctx.generator, ctx.biomes, cx, cz);
                                } else if (verify) {
                                    if (ctx.raw == null) ctx.raw = new RawTerrain(false);
                                    LodSample expected = ctx.raw.sample(ctx.generator, ctx.biomes, cx, cz);
                                    if (!sameSurface(expected, sample)) {
                                        gpuRawDisabled = true;
                                        gpuMismatches.incrementAndGet();
                                        System.err.println("[Claritas GPU raw] Parity mismatch at " + cx + "," + cz + "; falling back to CPU raw.");
                                        LodSample.recycle(sample);
                                        sample = expected;
                                    } else {
                                        gpuRawApproved.set(1);
                                        gpuRawSamples.incrementAndGet();
                                    }
                                } else {
                                    gpuRawSamples.incrementAndGet();
                                }
                                LodDecorator.decorate(sample);
                                isolatedRawSamples.incrementAndGet();
                                generated.incrementAndGet();
                                LodSparseReduction.Result prepared = manager.prepareContact(sample);
                                if (trace != null) { trace.rawEnd = trace.time(); trace.produced = trace.rawEnd; }
                                generationNanos.addAndGet(System.nanoTime() - start);
                                manager.offerSample(sample, key, requestEpoch, unvisited, prepared);
                            } catch (Throwable failure) {
                                if (requestEpoch == epoch) {
                                    failure.printStackTrace();
                                    enqueueForServer(key, requestEpoch);
                                }
                            } finally {
                                rawOutstanding.decrementAndGet();
                                finishGpuAdmission(batch);
                            }
                        };
                        try {
                            sparseWorkers.execute(finish);
                        } catch (RejectedExecutionException failure) {
                            rawOutstanding.decrementAndGet();
                            finishGpuAdmission(batch);
                            if (requestEpoch == epoch) enqueueForServer(key, requestEpoch);
                        }
                    });
                    asynchronous = true;
                    return;
                }
                if (context.raw == null) context.raw = new RawTerrain(false);
                LodSample sample = context.raw.sample(context.generator, context.biomes, cx, cz);
                if (requestEpoch != epoch) return;
                LodDecorator.decorate(sample);
                isolatedRawSamples.incrementAndGet();
                generated.incrementAndGet();
                LodSparseReduction.Result prepared = manager.prepareContact(sample);
                if (trace != null) trace.rawEnd = trace.time();
                generationNanos.addAndGet(System.nanoTime() - start);
                manager.offerSample(sample, key, requestEpoch, unvisited, prepared);
            } catch (Throwable failure) {
                if (requestEpoch == epoch) {
                    validation.rawWorkerFailed = true;
                    failure.printStackTrace();
                    enqueueForServer(key, requestEpoch);
                }
            } finally {
                if (!asynchronous) {
                    if (gpuAdmitted) gpuOutstanding.decrementAndGet();
                    rawOutstanding.decrementAndGet();
                    releaseWorker();
                }
            }
        };
        try {
            sparseWorkers.execute(task);
            return true;
        } catch (RejectedExecutionException rejected) {
            rawOutstanding.decrementAndGet();
            releaseWorker();
            return false;
        }
    }

    private static void recordDirectSparse(int level) {
        directSparseSamples.incrementAndGet();
        if (level < 5) directFineSparseSamples.incrementAndGet();
    }

    private static void enqueueForServer(long key, int requestEpoch) {
        if(LodWorkTrace.ENABLED){
            LodAimTrace.Sample trace=LodAimTrace.sample(key);
            if(trace!=null&&trace.enqueued==0)trace.enqueued=trace.time();
        }
        queued.incrementAndGet();
        queue.add(new long[]{key, requestEpoch});
    }

    static void reset(LodManager manager, int newEpoch) {
        target = manager;
        applyWorkerCount();
        epoch = newEpoch;
        sparseSession=null;
        clearCheckedSparse();
        sparseValidation=new LodSparseValidation(newEpoch);
        gpuChecks=new java.util.concurrent.atomic.AtomicIntegerArray(5);
        gpuApproved=new java.util.concurrent.atomic.AtomicIntegerArray(5);
        gpuRawChecks.set(0);gpuRawApproved.set(0);gpuRawDisabled=false;
        tileBatchSamples.set(0);gpuRawSamples.set(0);gpuRawFallbacks.set(0);
        if(LodGpuNoise.ENABLED)LodGpuNoise.reset(newEpoch);
    }

    /**
     * Called at the end of every server tick. Uses the idle part of the tick (keeping the whole tick
     * under ~40 of its 50 ms), at most {@code lodGenBudgetMs}.
     */
    public static void onServerTick(MinecraftServer server, long tickStartNanos) {
        if (queue.isEmpty())
            return;
        LodManager t = target;
        if (t == null || !(server instanceof IntegratedServer)) {
            drain();
            return;
        }
        int currentEpoch = t.worldEpoch();
        if (currentEpoch != epoch) return;
        WorldServer world = server.worldServerForDimension(t.worldDimension());
        if (world == null) {
            drain();
            return;
        }
        if (world != generatorWorld) {
            generatorWorld = world;
            generator = null;
            fastGenerator = null;
            flatPreset=null;
            surfaceSamples=surfaceFallbacks=surfaceValidatedColumns=surfaceMismatches=0;
            surfaceDisabled=false;
            sparseSamples.set(0);directSparseSamples.set(0);
            directFineSparseSamples.set(0);
            checkedSparseDispatched.set(0);
            isolationSamples.set(0);isolationMismatches.set(0);sparseWorkerFailed=false;
            isolatedRawSamples.set(0);isolatedRawMismatches.set(0);
            cpuBackpressureSamples.set(0);
        }
        long start = System.nanoTime();
        long idle = 40_000_000L - (start - tickStartNanos);
        long allowed=Math.max(0,Config.lodGenBudgetMs)*1_000_000L;
        if(t.highAltitude())allowed=Math.min(32_000_000L,allowed*8/5);
        long budget = Math.min(allowed, Math.max(2_000_000L, idle));
        boolean lookAhead = LodLoading.turbo() || Config.lodLoadingSpeed == 2;
        SparseSession tickSession = null;
        long[] req;
        while (currentEpoch == epoch && System.nanoTime() - start < budget
                && (lookAhead || sparseOutstanding.get() < sparseLimit(t)) && (req = queue.poll()) != null) {
            queued.decrementAndGet();
            if ((int) req[1] != currentEpoch)
                continue;
            int cx = LodMath.chunkKeyX(req[0]), cz = LodMath.chunkKeyZ(req[0]);
            int level=t.generationLevel(cx,cz);
            if(level<0){t.cancelSample(req[0],currentEpoch);continue;}
            LodAimTrace.Sample trace=LodWorkTrace.ENABLED&&level==0?LodAimTrace.sample(req[0]):null;
            if(trace!=null){
                trace.claimed=trace.time();
                trace.atClaim=sparseOutstanding.get();trace.rawAtClaim=rawOutstanding.get();
            }
            boolean workersFull = sparseOutstanding.get() >= sparseLimit(t);
            ensureGenerator(world);
            if(fastGenerator!=null && tickSession == null) {
                Entity player=world.playerEntities.isEmpty()?null:(Entity)world.playerEntities.get(0);
                tickSession=new SparseSession(t,currentEpoch,world.getSeed(),world.getWorldInfo().getTerrainType(),
                        player==null?cx:(int)Math.floor(player.posX/16),player==null?cz:(int)Math.floor(player.posZ/16),
                        ((LodHooks.ServerResidency)world.theChunkProviderServer).claritas$visitedRegions());
                sparseSession = tickSession;
            }
            boolean eligibleSparse = fastGenerator != null && !sparseWorkerFailed && Config.lodSurfaceGenerator
                    && t.sparseAtLevel(level) && !world.theChunkProviderServer.chunkExists(cx, cz);
            int sparseLevel = Math.min(4, level);
            LodSparseValidation validation = sparseValidation;
            // A saved lookup preceded enqueueing. Check server residency and the
            // seed path before letting a free worker start this between ticks.
            if (lookAhead && eligibleSparse && (workersFull || checkedSparsePending != 0)
                    && validation.allows(currentEpoch, sparseLevel, Config.lodValidateSurfaceSamples)) {
                queueCheckedSparse(new CheckedSparseRequest(tickSession, req[0], level, null));
                continue;
            }
            if (workersFull) { requeue(req); break; }
            if (eligibleSparse) {
                LodSample reference=validation.epoch==currentEpoch&&validation.reserveComparison(sparseLevel,Config.lodValidateSurfaceSamples)
                        ?((LodHooks.Generator) fastGenerator).sampleLodSparseSurface(cx,cz,sparseLevel):null;
                if(!dispatchSparse(tickSession, req[0], sparseLevel, reference, null)) {
                    if(reference!=null)validation.cancelComparison(sparseLevel);
                    LodSample.recycle(reference);
                    requeue(req);
                    break;
                }
                continue;
            }
            if (fastGenerator != null && Config.lodSurfaceGenerator && !t.sparseAtLevel(level)
                    && !world.theChunkProviderServer.chunkExists(cx, cz)
                    && dispatchRaw(t, world, req[0], currentEpoch, cx, cz)) {
                continue;
            }
            long t0 = System.nanoTime();
            if(trace!=null)trace.serverStart=trace.time();
            LodSample s;
            try {
                s = sample(world, cx, cz);
            } catch (Throwable e) {
                e.printStackTrace();
                s = null;
            }
            if(trace!=null)trace.serverEnd=trace.time();
            generationNanos.addAndGet(System.nanoTime() - t0);
            generated.incrementAndGet();
            t.offerSample(s, req[0], currentEpoch);
        }
    }

    private static void requeue(long[] request) {
        queued.incrementAndGet();
        queue.addFirst(request);
    }

    private static boolean queueCheckedSparse(CheckedSparseRequest request) {
        synchronized (checkedSparse) {
            if (request.session.epoch != epoch) return false;
            if (request.unvisited != null && checkedSparse.size() >= request.session.manager.generationQueueLimit()) return false;
            queued.incrementAndGet();
            checkedSparse.addLast(request);
            checkedSparsePending = checkedSparse.size();
        }
        dispatchCheckedSparse();
        return true;
    }

    static int checkedSparsePending() { return checkedSparsePending; }

    private static void dispatchCheckedSparse() {
        if (checkedSparsePending == 0) return;
        synchronized (checkedSparse) {
            while (!checkedSparse.isEmpty()) {
                CheckedSparseRequest request = checkedSparse.peekFirst();
                SparseSession session = request.session;
                if (session.epoch == epoch) {
                    LodVisitedRegions unvisited = request.unvisited;
                    if (unvisited != null && unvisited.mightHaveLoaded(LodMath.chunkKeyX(request.key), LodMath.chunkKeyZ(request.key))) {
                        session.manager.cancelSample(request.key, session.epoch);
                    } else if (sparseWorkerFailed || !Config.lodSurfaceGenerator) {
                        enqueueForServer(request.key, session.epoch);
                    } else {
                        if (!dispatchSparse(session, request.key, Math.min(4,request.level), null, unvisited))
                            break;
                        checkedSparseDispatched.incrementAndGet();
                        if (unvisited != null) recordDirectSparse(request.level);
                    }
                }
                checkedSparse.removeFirst();
                queued.decrementAndGet();
            }
            checkedSparsePending = checkedSparse.size();
        }
    }

    private static void clearCheckedSparse() {
        synchronized (checkedSparse) {
            queued.addAndGet(-checkedSparse.size());
            checkedSparse.clear();
            checkedSparsePending = 0;
        }
    }

    private static boolean admitWorker(LodManager manager) {
        int outstanding;
        do {
            outstanding = sparseOutstanding.get();
            if (outstanding >= sparseLimit(manager)) return false;
        } while (!sparseOutstanding.compareAndSet(outstanding, outstanding + 1));
        return true;
    }

    static int speedupGpuAdmissionLimit(int total, int workers) {
        return workers>1 ? total-Math.min(total/4,workers*16) : total;
    }

    private static boolean admitGpu(LodManager manager) {
        boolean shareWithCpu=LodLoading.turbo()&&Config.lodGpuWork==1&&!VERIFY_GPU;
        if(!shareWithCpu){
            gpuOutstanding.incrementAndGet();
            return true;
        }
        int limit=speedupGpuAdmissionLimit(sparseLimit(manager),workerCount());
        int outstanding;
        do {
            outstanding=gpuOutstanding.get();
            if(outstanding>=limit)return false;
        } while(!gpuOutstanding.compareAndSet(outstanding,outstanding+1));
        return true;
    }

    private static void finishGpuAdmission(LodGpuNoise.ReadbackBatch batch) {
        if(batch!=null)batch.release();
        gpuOutstanding.decrementAndGet();
        releaseWorker();
    }

    private static void releaseWorker() {
        sparseOutstanding.decrementAndGet();
        dispatchCheckedSparse();
    }

    /** Admit only after the integrated server confirms that the chunk is unloaded. */
    private static boolean dispatchRaw(LodManager manager, WorldServer world, long key, int requestEpoch, int cx, int cz) {
        LodSparseValidation validation = sparseValidation;
        if (validation.rawWorkerFailed || validation.epoch != requestEpoch || rawOutstanding.get() >= rawLimit(manager)
                || !admitWorker(manager)) {
            return false;
        }
        // Slot zero is the full-resolution seed path. Sparse validation uses levels 2–4.
        boolean qualified = validation.allows(requestEpoch, RAW_VALIDATION_SLOT, Config.lodValidateSurfaceSamples);
        if (!qualified && !validation.reserveComparison(RAW_VALIDATION_SLOT, Config.lodValidateSurfaceSamples)) {
            releaseWorker();
            return false;
        }
        try {
            LodSample reference = qualified ? null : sampleFullRaw(world, cx, cz);
            long seed = world.getSeed();
            WorldType type = world.getWorldInfo().getTerrainType();
            rawOutstanding.incrementAndGet();
            try {
                if(LodWorkTrace.ENABLED){
                    LodAimTrace.Sample trace=LodAimTrace.sample(key);
                    if(trace!=null)trace.rawDispatch=trace.time();
                }
                sparseWorkers.execute(() -> generateRaw(manager, key, requestEpoch, cx, cz, seed, type, validation, reference));
            } catch (RejectedExecutionException failure) {
                rawOutstanding.decrementAndGet();
                throw failure;
            }
            return true;
        } catch (RuntimeException failure) {
            if (!qualified) validation.cancelComparison(RAW_VALIDATION_SLOT);
            releaseWorker();
            return false;
        }
    }

    private static void generateRaw(LodManager manager, long key, int requestEpoch, int cx, int cz, long seed,
                                    WorldType type, LodSparseValidation validation, LodSample reference) {
        long start = System.nanoTime();
        LodAimTrace.Sample trace=LodWorkTrace.ENABLED?LodAimTrace.sample(key):null;
        if(trace!=null)trace.rawStart=trace.time();
        try {
            if (requestEpoch != epoch) return;
            if (manager.generationLevel(cx, cz) < 0) {
                if (reference != null) validation.cancelComparison(RAW_VALIDATION_SLOT);
                manager.cancelSample(key, requestEpoch);
                return;
            }
            if (validation.rawWorkerFailed) {
                enqueueForServer(key, requestEpoch);
                return;
            }
            SeedContext context = seedContext(requestEpoch, seed, type);
            if (context.raw == null) context.raw = new RawTerrain(false);
            LodSample sample = context.raw.sample(context.generator, context.biomes, cx, cz);
            if (requestEpoch != epoch) return;
            if (reference != null) {
                if (sameSurface(reference, sample)) {
                    validation.passed(RAW_VALIDATION_SLOT);
                } else {
                    validation.rawWorkerFailed = true;
                    isolatedRawMismatches.incrementAndGet();
                    sample = reference;
                    System.err.println("[Claritas LOD] Isolated raw terrain mismatch; retaining server-thread sampling.");
                }
            }
            LodDecorator.decorate(sample);
            isolatedRawSamples.incrementAndGet();
            generated.incrementAndGet();
            LodSparseReduction.Result prepared=manager.prepareContact(sample);
            if(trace!=null)trace.rawEnd=trace.time();
            generationNanos.addAndGet(System.nanoTime() - start);
            manager.offerSample(sample,key,requestEpoch,null,prepared);
        } catch (Throwable failure) {
            if (requestEpoch == epoch) {
                validation.rawWorkerFailed = true;
                failure.printStackTrace();
                enqueueForServer(key, requestEpoch);
            }
        } finally {
            rawOutstanding.decrementAndGet();
            releaseWorker();
        }
    }

    private static boolean dispatchSparse(SparseSession session, long key, int level, LodSample reference,
                                          LodVisitedRegions unvisited) {
        LodManager t = session.manager;
        int requestEpoch = session.epoch;
        long seed = session.seed;
        WorldType type = session.type;
        LodSparseValidation validation=sparseValidation;
        if(validation.epoch!=requestEpoch||!admitWorker(t))return false;
        LodAimTrace.Sample trace=LodAimTrace.sample(key);
        if(trace!=null)trace.dispatch=trace.time();
        Runnable task = () -> {
            long begin=System.nanoTime();
            if(trace!=null)trace.worker=trace.time();
            boolean asynchronous=false, gpuAdmitted=false;
            try {
                if(requestEpoch!=epoch){LodSample.recycle(reference);return;}
                int cx=LodMath.chunkKeyX(key),cz=LodMath.chunkKeyZ(key);
                if (unvisited != null && unvisited.mightHaveLoaded(cx, cz)) {
                    t.cancelSample(key, requestEpoch);
                    return;
                }
                int currentLevel = t.generationLevel(cx, cz);
                if (currentLevel < level || !t.sparseAtLevel(currentLevel)) {
                    if (reference != null) validation.cancelComparison(level);
                    LodSample.recycle(reference);
                    if (currentLevel < 0) t.cancelSample(key, requestEpoch);
                    else enqueueForServer(key, requestEpoch);
                    return;
                }
                SeedContext context=seedContext(requestEpoch,seed,type);
                java.util.concurrent.atomic.AtomicIntegerArray checks=gpuChecks,approved=gpuApproved;
                boolean gpuEligible=level>=2&&LodGpuNoise.available()&&(checks.get(level)<4||approved.get(level)!=0);
                gpuAdmitted=gpuEligible&&admitGpu(t);
                if(gpuAdmitted){
                    LodSparseTerrain terrain=((LodHooks.Generator)context.generator).prepareLodSparseTerrain(cx,cz,level,seed);
                    boolean verify=VERIFY_GPU||checks.getAndIncrement(level)<4;
                    if(trace!=null)trace.gpu=trace.time();
                    LodGpuNoise.submit(requestEpoch,terrain,(batch,offset,error)->{
                        if(trace!=null)trace.callback=trace.time();
                        Runnable finish=()->{
                            if(trace!=null)trace.finish=trace.time();
                            try {
                                if(requestEpoch!=epoch){LodSample.recycle(reference);return;}
                                LodSample sample;
                                if(error!=null||LodGpuNoise.failed())sample=cpuSparse(requestEpoch,seed,type,cx,cz,level);
                                else {
                                    double[] noise=batch.values;
                                    sample=terrain.finish(noise,offset);
                                    if(verify){
                                        double[] expectedNoise=terrain.referenceNoise();double max=0;long different=0;int worst=0;
                                        for(int i=0;i<expectedNoise.length;++i){double actual=noise[offset+i],delta=Math.abs(actual-expectedNoise[i]);if(!Double.isFinite(delta)){max=Double.POSITIVE_INFINITY;worst=i;break;}
                                            if(delta>max){max=delta;worst=i;}if(Double.doubleToLongBits(actual)!=Double.doubleToLongBits(expectedNoise[i]))++different;}
                                        gpuRawDifferences.addAndGet(different);
                                        LodSample expected=cpuSparse(requestEpoch,seed,type,cx,cz,level);
                                        if(max>1e-8||!sameSurface(expected,sample)){
                                            gpuMismatches.incrementAndGet();LodGpuNoise.reject("terrain parity at "+cx+","+cz+" L"+level+", raw max error "+max+" index="+worst+" actual="+noise[offset+worst]+" expected="+expectedNoise[worst]);
                                            LodSample.recycle(sample);sample=expected;
                                        }else {LodSample.recycle(expected);gpuValidated.incrementAndGet();approved.set(level,1);}
                                    }
                                }
                                publishSparse(t, key, requestEpoch, level, reference, validation, sample, begin, unvisited);
                            }catch(Throwable failure){sparseFailure(key,requestEpoch,reference,failure);}
                            finally{finishGpuAdmission(batch);}
                        };
                        try{sparseWorkers.execute(finish);}
                        catch(RejectedExecutionException failure){
                            finishGpuAdmission(batch);
                            sparseFailure(key,requestEpoch,reference,failure);
                        }
                    });
                    asynchronous=true;return;
                }
                LodSample sample=((LodHooks.Generator)context.generator).sampleLodSparseSurface(cx,cz,level);
                publishSparse(t, key, requestEpoch, level, reference, validation, sample, begin, unvisited);
                if(gpuEligible)cpuBackpressureSamples.incrementAndGet();
            } catch(Throwable e) {
                sparseFailure(key,requestEpoch,reference,e);
            } finally {
                if(!asynchronous){
                    if(gpuAdmitted)gpuOutstanding.decrementAndGet();
                    releaseWorker();
                }
            }
        };
        try {
            sparseWorkers.execute(task);
        } catch (RejectedExecutionException rejected) {
            sparseOutstanding.decrementAndGet();
            return false;
        }
        return true;
    }

    private static LodSample cpuSparse(int requestEpoch,long seed,WorldType type,int cx,int cz,int level){
        return ((LodHooks.Generator)seedContext(requestEpoch,seed,type).generator).sampleLodSparseSurface(cx,cz,level);
    }

    private static SeedContext seedContext(int requestEpoch,long seed,WorldType type) {
        SeedContext context=SEED_CONTEXT.get();
        if(context==null||context.epoch!=requestEpoch){context=new SeedContext(requestEpoch,seed,type);SEED_CONTEXT.set(context);}
        return context;
    }
    private static void sparseFailure(long key,int requestEpoch,LodSample reference,Throwable error){
        error.printStackTrace();
        LodSample.recycle(reference);
        if (requestEpoch == epoch) {
            sparseWorkerFailed = true;
            enqueueForServer(key, requestEpoch);
        }
    }
    private static void publishSparse(LodManager t,long key,int requestEpoch,int level,LodSample reference,
                                      LodSparseValidation validation,LodSample sample,long begin,LodVisitedRegions unvisited){
        if(requestEpoch!=epoch){LodSample.recycle(sample);LodSample.recycle(reference);return;}
        if(reference!=null){
            isolationSamples.incrementAndGet();
            if(!sameSurface(reference,sample)){
                isolationMismatches.incrementAndGet();sparseWorkerFailed=true;LodSample.recycle(sample);sample=reference;
                System.err.println("[Neodymium LOD] Isolated density mismatch; retaining server-thread sampling.");
            }else validation.passed(level);
            if(sample!=reference)LodSample.recycle(reference);
        }
        LodDecorator.decorate(sample);sparseSamples.incrementAndGet();generated.incrementAndGet();
        LodSparseReduction.Result reduced=t.reduceAimedSparse(sample);
        LodAimTrace.Sample trace=LodAimTrace.sample(key);
        if(trace!=null)trace.produced=trace.time();
        generationNanos.addAndGet(System.nanoTime()-begin);t.offerSample(sample,key,requestEpoch,unvisited,reduced);
    }

    private static boolean sameSurface(LodSample a,LodSample b){
        return Arrays.equals(a.height,b.height)&&Arrays.equals(a.block,b.block)&&Arrays.equals(a.meta,b.meta)
                &&Arrays.equals(a.biome,b.biome)&&Arrays.equals(a.depth,b.depth)
                &&Arrays.equals(a.floorBlock,b.floorBlock)&&Arrays.equals(a.floorMeta,b.floorMeta)
                &&Arrays.equals(a.sideBlock,b.sideBlock)&&Arrays.equals(a.sideMeta,b.sideMeta)
                &&Arrays.equals(a.groundHeight,b.groundHeight)&&Arrays.equals(a.groundBlock,b.groundBlock)
                &&Arrays.equals(a.groundMeta,b.groundMeta)&&Arrays.equals(a.trunk,b.trunk)&&Arrays.equals(a.detached,b.detached);
    }

    private static void drain() {
        clearCheckedSparse();
        while (queue.poll() != null)
            queued.decrementAndGet();
    }

    private static LodSample sample(WorldServer world, int cx, int cz) {
        if (world.theChunkProviderServer.chunkExists(cx, cz)) {
            // Already loaded on the server: use the real thing.
            Chunk c = world.getChunkFromChunkCoords(cx, cz);
            LodSample s = LodSampler.sample(c, LodSample.SOURCE_SERVER);
            // Population is offset by eight blocks, so the chunk's own flag alone
            // misses the half-chunk strips contributed by its western/northern neighbors.
            int missing=0;
            for(int z=0;z<2;++z)for(int x=0;x<2;++x) {
                int px=cx+x-1,pz=cz+z-1;
                if(!world.theChunkProviderServer.chunkExists(px,pz)
                        ||!world.getChunkFromChunkCoords(px,pz).isTerrainPopulated)missing|=1<<(z*2+x);
            }
            if(missing!=0)LodDecorator.decorate(s,missing);
            return s;
        }
        ensureGenerator(world);
        if(flatPreset!=null){
            LodSample sample=LodSampler.sampleFlat(cx,cz,flatPreset);
            LodDecorator.decorate(sample);return sample;
        }
        if (fastGenerator != null) {
            LodSample s=null;
            int level=target==null?0:target.generationLevel(cx,cz);
            if(target!=null && target.sparseAtLevel(level) && Config.lodSurfaceGenerator) {
                s=((LodHooks.Generator) fastGenerator).sampleLodSparseSurface(cx,cz,Math.min(4,level));
                sparseSamples.incrementAndGet();LodDecorator.decorate(s);return s;
            }
            if(Config.lodSurfaceGenerator && !surfaceDisabled && target!=null && target.useSurfaceGenerator(cx,cz))
                s=sampleSurface(world,cx,cz);
            if(s==null)s=sampleFullRaw(world,cx,cz);
            LodDecorator.decorate(s);
            return s;
        }
        // Other world types (e.g. flat): generate a throwaway chunk with the world's own generator type.
        Chunk c = generator.provideChunk(cx, cz);
        LodSample s = LodSampler.sample(c, LodSample.SOURCE_GENERATED);
        LodDecorator.decorate(s);
        return s;
    }

    private static LodSample sampleFullRaw(WorldServer world,int cx,int cz) {
        return serverRaw.sample(fastGenerator, world.getWorldChunkManager(), cx, cz);
    }

    private static final class RawTerrain {
        private final boolean cacheBiomes;
        private final short[] blocks = new short[32768];
        private final byte[] metas = new byte[32768];
        private final byte[] ids = new byte[256];
        private BiomeGenBase[] biomeBuffer;

        RawTerrain(boolean cacheBiomes) {
            this.cacheBiomes = cacheBiomes;
        }

        LodSample sample(ChunkProviderGenerate generator, WorldChunkManager biomes, int cx, int cz) {
            ((LodHooks.Generator) generator).setLodSeed(cx*341873128712L+cz*132897987541L);
            Arrays.fill(metas, (byte) 0);
            generator.generateTerrain(cx, cz, blocks, metas);
            // Worker biome caches do not receive the world's cache cleanup tick.
            biomeBuffer = cacheBiomes
                    ? biomes.loadBlockGeneratorData(biomeBuffer, cx*16, cz*16, 16, 16)
                    : biomes.getBiomeGenAt(biomeBuffer, cx*16, cz*16, 16, 16, false);
            generator.replaceBlocksForBiome(cx, cz, blocks, metas, biomeBuffer);
            for (int i = 0; i < 256; ++i) ids[i] = (byte) biomeBuffer[i].biomeID;
            return LodSampler.sampleRaw(cx, cz, blocks, metas, ids, LodSample.SOURCE_GENERATED);
        }
    }

    private static LodSample sampleSurface(WorldServer world,int cx,int cz) {
        if(!((LodHooks.Generator) fastGenerator).sampleLodTerrainTop(cx,cz,surfaceHeights,biomeIds,surfaceThin)) {
            ++surfaceFallbacks;return null;
        }
        LodSample s=new LodSample(cx,cz,LodSample.SOURCE_GENERATED);
        for(int i=0;i<256;++i) {
            BiomeGenBase b=BiomeGenBase.biomeList[biomeIds[i]&255];
            int h=surfaceHeights[i],id,meta;
            s.biome[i]=biomeIds[i];
            if(h<=62) {
                s.depth[i]=(byte)(63-h);
                s.floorBlock[i]=(short)(surfaceThin[i]?Block.stone.blockID:b.fillerBlock);
                s.floorMeta[i]=b.fillerBlockMetadata;
                h=63;id=Block.waterStill.blockID;meta=0;
            } else if(surfaceThin[i] || b.topBlock==0) {
                --h;id=surfaceThin[i]?Block.stone.blockID:b.fillerBlock;
                meta=surfaceThin[i]?0:b.fillerBlockMetadata;
            } else {id=b.topBlock;meta=b.topBlockMetadata;}
            s.height[i]=s.groundHeight[i]=(short)h;
            s.block[i]=s.sideBlock[i]=s.groundBlock[i]=(short)id;
            s.meta[i]=s.sideMeta[i]=s.groundMeta[i]=(byte)meta;
        }
        ++surfaceSamples;
        if(surfaceValidatedColumns<Math.max(0,Config.lodValidateSurfaceSamples)*256L) {
            LodSample reference=sampleFullRaw(world,cx,cz);
            boolean different=false;
            for(int i=0;i<256;++i) {
                if(s.height[i]!=reference.height[i] || s.block[i]!=reference.block[i] || s.meta[i]!=reference.meta[i]
                        ||s.depth[i]!=reference.depth[i] || s.floorBlock[i]!=reference.floorBlock[i]
                        ||s.floorMeta[i]!=reference.floorMeta[i]){++surfaceMismatches;different=true;}
            }
            surfaceValidatedColumns+=256;
            if(different) {
                surfaceDisabled=true;
                System.out.println("[Neodymium LOD] Surface validation mismatch; retaining full generation for this world.");
                return reference;
            }
        }
        return s;
    }

    private static void ensureGenerator(WorldServer world) {
        if (generator != null || fastGenerator != null || flatPreset!=null)
            return;
        if(world.getWorldInfo().getTerrainType()==WorldType.FLAT){
            flatPreset=FlatGeneratorInfo.createFlatGeneratorFromString(world.getWorldInfo().getGeneratorOptions());return;
        }
        IChunkProvider p = world.provider.createChunkGenerator();
        if (p != null && p.getClass() == ChunkProviderGenerate.class) {
            // Separate instance without map features: no structure bookkeeping that would grow forever.
            fastGenerator = new ChunkProviderGenerate(world, world.getSeed(), false);
        } else {
            generator = p;
        }
    }
}

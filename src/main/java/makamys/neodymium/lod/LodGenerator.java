/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import net.minecraft.server.MinecraftServer;
import net.minecraft.src.*;

import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Produces LOD samples for unexplored terrain. Live chunks and full fallback generation stay on the
 * integrated server. Distant density cells use two isolated workers, each owning noise generators,
 * biome layers and the existing thread-local IntCache. They never access a mutable world. Results
 * are immutable after publication and applied on the client. No world chunks are registered/saved.
 */
public final class LodGenerator {
    private static final ConcurrentLinkedQueue<long[]> queue = new ConcurrentLinkedQueue<>();
    static final AtomicInteger queued = new AtomicInteger();
    static final AtomicLong generated = new AtomicLong();
    static final AtomicLong generationNanos = new AtomicLong();

    /** Requests from older sessions are dropped. */
    static volatile int epoch;
    static volatile int dimension;
    static volatile LodManager target;

    private static WorldServer generatorWorld;
    private static IChunkProvider generator;
    private static ChunkProviderGenerate fastGenerator;
    private static FlatGeneratorInfo flatPreset;
    private static final short[] blocks = new short[32768];
    private static final byte[] metas = new byte[32768];
    private static final byte[] biomeIds = new byte[256];
    private static BiomeGenBase[] biomeBuf;
    private static final short[] surfaceHeights=new short[256];
    private static final boolean[] surfaceThin=new boolean[256];
    public static volatile long surfaceSamples,surfaceFallbacks,surfaceValidatedColumns,surfaceMismatches;
    public static volatile boolean surfaceDisabled;
    public static final AtomicLong sparseSamples=new AtomicLong();
    static final AtomicInteger sparseOutstanding=new AtomicInteger();
    private static final ExecutorService sparseWorkers=Executors.newFixedThreadPool(2,r->{Thread th=new Thread(r,"LOD density sampler");th.setDaemon(true);return th;});
    private static final ThreadLocal<SparseContext> sparseContext=new ThreadLocal<>();
    private static final int[] isolationChecks=new int[5];
    public static final AtomicLong isolationSamples=new AtomicLong(),isolationMismatches=new AtomicLong();
    private static volatile boolean sparseWorkerFailed;
    private static final class SparseContext {
        final int epoch;final ChunkProviderGenerate generator;
        SparseContext(int epoch,long seed,WorldType type){this.epoch=epoch;
            generator=new ChunkProviderGenerate(null,seed,false);
            ((LodHooks.Generator) generator).setLodBiomeManager(new WorldChunkManager(seed,type));}
    }

    private LodGenerator() {}

    static void enqueue(long chunkKey, int requestEpoch) {
        queued.incrementAndGet();
        queue.add(new long[]{chunkKey, requestEpoch});
    }

    static void reset(LodManager manager, int newEpoch, int dim) {
        target = manager;
        dimension = dim;
        epoch = newEpoch;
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
        WorldServer world = server.worldServerForDimension(dimension);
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
            sparseSamples.set(0);
            Arrays.fill(isolationChecks,0);isolationSamples.set(0);isolationMismatches.set(0);sparseWorkerFailed=false;
        }
        long start = System.nanoTime();
        long idle = 40_000_000L - (start - tickStartNanos);
        long allowed=Math.max(0,Config.lodGenBudgetMs)*1_000_000L;
        if(t.highAltitude())allowed=Math.min(32_000_000L,allowed*8/5);
        long budget = Math.min(allowed, Math.max(2_000_000L, idle));
        int currentEpoch = epoch;
        long[] req;
        while (sparseOutstanding.get()<128 && System.nanoTime() - start < budget && (req = queue.poll()) != null) {
            queued.decrementAndGet();
            if ((int) req[1] != currentEpoch)
                continue;
            int cx = LodMath.chunkKeyX(req[0]), cz = LodMath.chunkKeyZ(req[0]);
            int level=t.generationLevel(cx,cz);
            if(level<0){t.cancelSample(req[0],currentEpoch);continue;}
            ensureGenerator(world);
            if(fastGenerator!=null && !sparseWorkerFailed && Config.lodSurfaceGenerator && t.sparseAtLevel(level)
                    && !world.theChunkProviderServer.chunkExists(cx,cz)) {
                long key=req[0],seed=world.getSeed();WorldType type=world.getWorldInfo().getTerrainType();
                int sparseLevel=Math.min(4,level);
                LodSample reference=isolationChecks[sparseLevel]++<Math.min(4,Config.lodValidateSurfaceSamples)
                        ?((LodHooks.Generator) fastGenerator).sampleLodSparseSurface(cx,cz,sparseLevel):null;
                sparseOutstanding.incrementAndGet();
                sparseWorkers.execute(()->{
                    long begin=System.nanoTime();
                    try {
                        if(currentEpoch!=epoch)return;
                        if(t.generationLevel(cx,cz)<0){t.cancelSample(key,currentEpoch);return;}
                        SparseContext context=sparseContext.get();
                        if(context==null||context.epoch!=currentEpoch){context=new SparseContext(currentEpoch,seed,type);sparseContext.set(context);}
                        LodSample sample=((LodHooks.Generator) context.generator).sampleLodSparseSurface(cx,cz,sparseLevel);
                        if(currentEpoch!=epoch)return;
                        if(reference!=null){
                            isolationSamples.incrementAndGet();
                            if(!sameSparseSurface(reference,sample)){
                                isolationMismatches.incrementAndGet();sparseWorkerFailed=true;sample=reference;
                                System.err.println("[Neodymium LOD] Isolated density mismatch; retaining server-thread sampling.");
                            }
                        }
                        LodDecorator.decorate(sample);
                        sparseSamples.incrementAndGet();generated.incrementAndGet();
                        generationNanos.addAndGet(System.nanoTime()-begin);
                        t.offerSample(sample,key,currentEpoch);
                    }catch(Throwable e){e.printStackTrace();sparseWorkerFailed=true;
                        if(currentEpoch==epoch){queued.incrementAndGet();queue.add(new long[]{key,currentEpoch});}}
                    finally{sparseOutstanding.decrementAndGet();}
                });
                continue;
            }
            long t0 = System.nanoTime();
            LodSample s;
            try {
                s = sample(world, cx, cz);
            } catch (Throwable e) {
                e.printStackTrace();
                s = null;
            }
            generationNanos.addAndGet(System.nanoTime() - t0);
            generated.incrementAndGet();
            t.offerSample(s, req[0], currentEpoch);
        }
    }

    private static boolean sameSparseSurface(LodSample a,LodSample b){
        return Arrays.equals(a.height,b.height)&&Arrays.equals(a.block,b.block)&&Arrays.equals(a.meta,b.meta)
                &&Arrays.equals(a.biome,b.biome)&&Arrays.equals(a.depth,b.depth)
                &&Arrays.equals(a.floorBlock,b.floorBlock)&&Arrays.equals(a.floorMeta,b.floorMeta);
    }

    private static void drain() {
        while (queue.poll() != null)
            queued.decrementAndGet();
    }

    private static LodSample sample(WorldServer world, int cx, int cz) {
        if (world.theChunkProviderServer.chunkExists(cx, cz)) {
            // Already loaded on the server: use the real thing.
            Chunk c = world.getChunkFromChunkCoords(cx, cz);
            LodSample s = LodSampler.sample(c, LodSample.SOURCE_GENERATED);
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
        ((LodHooks.Generator) fastGenerator).setLodSeed(cx*341873128712L+cz*132897987541L);
        Arrays.fill(metas,(byte)0);
        fastGenerator.generateTerrain(cx,cz,blocks,metas);
        biomeBuf=world.getWorldChunkManager().loadBlockGeneratorData(biomeBuf,cx*16,cz*16,16,16);
        fastGenerator.replaceBlocksForBiome(cx,cz,blocks,metas,biomeBuf);
        for(int i=0;i<256;++i)biomeIds[i]=(byte)biomeBuf[i].biomeID;
        return LodSampler.sampleRaw(cx,cz,blocks,metas,biomeIds,LodSample.SOURCE_GENERATED);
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

package makamys.neodymium.lod;

import java.io.File;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

/** Cache format, snapshot ownership, and concurrent read/write validation. */
public class CacheRoundTripCheck {
    private static LodRegionIO.TileData frame(int revision){
        int n=LodMath.CELL_COUNT;short[] height=new short[n],top=new short[n],side=new short[n],ground=new short[n];
        int[] color=new int[n],aux=new int[n],groundColor=new int[n];byte[] flags=new byte[n];long[] detached=new long[n];
        Arrays.fill(height,(short)(70+revision%120));Arrays.fill(top,(short)revision);Arrays.fill(side,(short)-revision);
        Arrays.fill(ground,(short)(65+revision%120));Arrays.fill(color,0xff000000|revision);Arrays.fill(aux,revision^0x5a5a5a5a);
        Arrays.fill(groundColor,revision^0x02020202);Arrays.fill(flags,(byte)3);Arrays.fill(detached,(1L<<48)|revision);
        return new LodRegionIO.TileData(5,-33,49,height,color,aux,top,side,ground,groundColor,flags,detached);
    }
    private static void validate(LodRegionIO.TileData tile){
        int revision=tile.color[0]&0xffffff;LodRegionIO.TileData expected=frame(revision);
        if(tile.level!=5||tile.tx!=-33||tile.tz!=49||!Arrays.equals(tile.height,expected.height)
                ||!Arrays.equals(tile.color,expected.color)||!Arrays.equals(tile.aux,expected.aux)
                ||!Arrays.equals(tile.topState,expected.topState)||!Arrays.equals(tile.sideState,expected.sideState)
                ||!Arrays.equals(tile.ground,expected.ground)||!Arrays.equals(tile.groundColor,expected.groundColor)
                ||!Arrays.equals(tile.flags,expected.flags)||!Arrays.equals(tile.detached,expected.detached))
            throw new AssertionError("Corrupt or mixed cache snapshot "+revision);
    }
    public static void main(String[] args)throws Exception{
        File directory=Files.createTempDirectory("claritas-cache-check-").toFile();
        LodTile tile=new LodTile(5,-33,49);tile.height[0]=123;tile.color[0]=456;tile.flags[0]=3;
        for(int i=0;i<LodMath.CELL_COUNT;i++)tile.setDetached(i,0);
        if(tile.copyDetached()!=null||tile.detachedAt(255)!=0)throw new AssertionError("Zero write allocated or changed data");
        LodRegionIO.TileData empty=LodRegionIO.TileData.copyOf(tile);
        LodRegionIO.write(directory,5,-3,3,Collections.singletonList(empty));
        if(LodRegionIO.read(directory,5,-3,3).get(0).detached!=null)throw new AssertionError("Empty cache layer materialized");
        File file=LodRegionIO.fileFor(directory,5,-3,3);
        byte[] sparseBytes;
        try (var input=new java.util.zip.GZIPInputStream(Files.newInputStream(file.toPath()))) { sparseBytes=input.readAllBytes(); }
        // A dense all-zero legacy snapshot must serialize to the same bytes,
        // and a preexisting non-authoritative surface must be cleared during merge.
        var denseEmpty=new LodRegionIO.TileData(empty.level,empty.tx,empty.tz,empty.height,empty.color,empty.aux,
                empty.topState,empty.sideState,empty.ground,empty.groundColor,empty.flags,new long[LodMath.CELL_COUNT]);
        LodRegionIO.write(directory,5,-3,3,Collections.singletonList(denseEmpty));
        try (var input=new java.util.zip.GZIPInputStream(Files.newInputStream(file.toPath()))) {
            if(!Arrays.equals(sparseBytes,input.readAllBytes()))throw new AssertionError("Empty cache format changed");
        }
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        LodTile stale=store.getOrCreate(5,-33,49,0);
        stale.flags[0]=LodTile.KNOWN;stale.setDetached(0,987);
        store.mergeLoaded(store.regionFor(5,-33,49),LodRegionIO.read(directory,5,-3,3),1);
        if(stale.detachedAt(0)!=0||stale.height[0]!=123)throw new AssertionError("Authoritative zero did not replace old surface");
        tile.setDetached(0,789);
        LodRegionIO.TileData copy=LodRegionIO.TileData.copyOf(tile);
        tile.height[0]=0;tile.color[0]=0;tile.flags[0]=0;tile.setDetached(0,0);
        if(tile.detachedAt(0)!=0||empty.detached!=null)throw new AssertionError("Zero clear or empty snapshot alias");
        if(copy.height[0]!=123||copy.color[0]!=456||copy.flags[0]!=3||copy.detached[0]!=789)throw new AssertionError("Snapshot aliases live arrays");
        copy.flags[1]=3;
        LodRegionIO.write(directory,5,-3,3,List.of(copy));
        byte[] legacy;
        try(var input=new java.util.zip.GZIPInputStream(Files.newInputStream(file.toPath()))){legacy=input.readAllBytes();}
        java.nio.ByteBuffer.wrap(legacy).putInt(4,18);
        try(var output=new java.util.zip.GZIPOutputStream(Files.newOutputStream(file.toPath()))){output.write(legacy);}
        var refresh=LodRegionIO.read(directory,5,-3,3,true).get(0);
        if(refresh.flags[0]!=0||refresh.flags[1]!=3||LodRegionIO.read(directory,5,-3,3,false).get(0).flags[0]!=3)
            throw new AssertionError("Legacy sky refresh must preserve ordinary cells and multiplayer data");
        LodRegionIO.write(directory,5,-3,3,Collections.singletonList(frame(0)));
        ExecutorService threads=Executors.newFixedThreadPool(5);List<Future<?>> jobs=new ArrayList<>();
        try{
            for(int writer=0;writer<2;++writer){final int base=writer*250;jobs.add(threads.submit(()->{
                try{for(int i=0;i<250;++i)LodRegionIO.write(directory,5,-3,3,Collections.singletonList(frame(base+i)));}
                catch(Exception error){throw new RuntimeException(error);}
            }));}
            for(int reader=0;reader<3;++reader)jobs.add(threads.submit(()->{
                try{for(int i=0;i<500;++i){List<LodRegionIO.TileData> data=LodRegionIO.read(directory,5,-3,3);if(data.size()!=1)throw new AssertionError("Missing cache entry");validate(data.get(0));}}
                catch(Exception error){throw new RuntimeException(error);}
            }));
            for(Future<?> job:jobs)job.get();
        }finally{threads.shutdownNow();}
        validate(LodRegionIO.read(directory,5,-3,3).get(0));
        System.out.println("PASS: immutable snapshot, negative coordinates, all persisted arrays, 500 writes and 1500 concurrent reads");
        System.out.println("Temporary fixture: "+directory);
    }
}

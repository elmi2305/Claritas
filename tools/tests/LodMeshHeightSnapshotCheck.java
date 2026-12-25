package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.util.*;
import net.fabricmc.loader.impl.launch.*;
import net.minecraft.src.Block;

/** Compare cached client snapshots and actual mesh payloads with the original query path. */
public class LodMeshHeightSnapshotCheck {
    static void set(Object target,String name,Object value)throws Exception{
        Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);f.set(target,value);
    }
    static void initializeBlocks()throws Exception{
        Field launcher=FabricLauncherBase.class.getDeclaredField("launcher");launcher.setAccessible(true);
        launcher.set(null,Proxy.newProxyInstance(FabricLauncher.class.getClassLoader(),new Class<?>[]{FabricLauncher.class},(p,m,v)->{
            if(m.getName().equals("getEnvironmentType"))return net.fabricmc.api.EnvType.SERVER;
            throw new UnsupportedOperationException(m.toString());
        }));
        Class.forName(Block.class.getName());
        Class<?> type=Class.forName("makamys.neodymium.lod.LodColors$Table");
        Constructor<?> constructor=type.getDeclaredConstructor();constructor.setAccessible(true);Object table=constructor.newInstance();
        int n=Block.blocksList.length*16;int[] base=new int[n];char[] icons=new char[n];boolean[] water=new boolean[n];
        for(int i=0;i<n;++i){base[i]=0xff000000|(i*3127&0xffffff);icons[i]=(char)(i%3000);water[i]=(i>>4)==8||(i>>4)==9;}
        set(table,"topBase",base);set(table,"sideBase",base);set(table,"topIcon",icons);set(table,"sideIcon",icons);
        set(table,"topTint",new byte[n]);set(table,"sideTint",new byte[n]);set(table,"water",water);set(table,"dirtState",Block.dirt.blockID<<4);
        Field published=LodColors.class.getDeclaredField("table");published.setAccessible(true);published.set(null,table);
    }
    static LodStore fixture(Random random,int level,int tx,int tz){
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        int[] ids={Block.stone.blockID,Block.grass.blockID,Block.dirt.blockID,Block.sand.blockID,8,9,Block.snow.blockID,Block.leaves.blockID};
        for(int other=Math.max(0,level-1);other<=Math.min(LodMath.MAX_LEVEL,level+3);++other){
            int shift=other-level,cx=shift>=0?tx>>shift:tx<<-shift,cz=shift>=0?tz>>shift:tz<<-shift;
            for(int z=-1;z<=1;++z)for(int x=-1;x<=1;++x){
                LodTile tile=store.getOrCreate(other,cx+x,cz+z,0);
                for(int i=0;i<LodMath.CELL_COUNT;++i){
                    if(random.nextInt(6)==0)continue;
                    int id=ids[random.nextInt(ids.length)],ts=(id<<4)|random.nextInt(8),ss=Block.dirt.blockID<<4;
                    byte flags=(byte)(LodTile.KNOWN|LodTile.CENTER|(id==Block.leaves.blockID?LodTile.TRUNK:0));
                    int h=1+random.nextInt(319);tile.setCell(i,h,random.nextInt()|0xff000000,random.nextInt()|0xff000000,ts,ss,flags);
                    tile.setGround(i,Math.max(0,h-random.nextInt(24)),0xff332211);
                }
            }
        }
        return store;
    }
    static void same(LodMesher.Result a,LodMesher.Result b){
        if(!Arrays.equals(a.data,b.data)||a.vertexCount!=b.vertexCount||!Arrays.equals(a.faceCounts,b.faceCounts)
                ||!Arrays.equals(a.bounds,b.bounds)||a.minY!=b.minY||a.maxY!=b.maxY||a.key!=b.key||a.version!=b.version
                ||a.good!=b.good||a.complete!=b.complete||a.anchorX!=b.anchorX||a.anchorZ!=b.anchorZ)
            throw new AssertionError("Cached heights changed actual mesh bytes, bounds, faces or metadata");
    }
    static void samePacked(LodMesher.Result interleaved,LodMesher.Result packed){
        int count=interleaved.vertexCount, positions=count*16;
        if(!packed.packedMaterials||count!=packed.vertexCount||packed.data.length!=count*18
                ||!Arrays.equals(interleaved.faceCounts,packed.faceCounts)||!Arrays.equals(interleaved.bounds,packed.bounds)
                ||interleaved.minY!=packed.minY||interleaved.maxY!=packed.maxY)
            throw new AssertionError("Packed mesh changed length, order or bounds");
        for(int i=0;i<count;++i){
            int original=i*24, vertex=i*16, material=positions+(i/4)*8;
            byte expectedAlpha=interleaved.data[original+15];
            if(LodMesher.DEFER_QUAD_MATERIALS && (interleaved.data[original+22] & 0x0c)==0)
                expectedAlpha|=0x80;
            if(!Arrays.equals(interleaved.data,original,original+15,packed.data,vertex,vertex+15)
                    ||packed.data[vertex+15]!=expectedAlpha
                    ||!Arrays.equals(interleaved.data,original+16,original+24,packed.data,material,material+8))
                throw new AssertionError("Packed position, RGB, alpha flag or material differs from its source quad");
        }
    }
    // At the recorded 16x coastal seam the live same-tier neighbor
    // can be high while the published L7 water stands at 62 8/9.
    // Probe actual indexed quads at both crossing points, not just
    // the eligibility predicate or a sky-colored pixel.
    private static void dryContactCheck(){
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        store.maxLevel=7;
        LodTile tile=store.getOrCreate(4,44,12,0);
        for(int i=0;i<256;++i){
            int id=i==16*13?9:Block.grass.blockID;
            int h=i==16*11?77:id==9?63:69;
            tile.setCell(i,h,0xff88cc33,0xff987654,id<<4,Block.dirt.blockID<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));
        }
        float[] relief=new float[256];float[][] edges=new float[4][16];
        for(int i=0;i<256;++i)relief[i]=tile.height[i];
        for(float[] side:edges)java.util.Arrays.fill(side,79);
        LodMesher.Heights profile=new LodMesher.Heights(relief,edges);
        for(boolean zoom:new boolean[]{false,true})for(boolean packed:new boolean[]{false,true}){
            LodMesher.Input in=new LodMesher.Input(store,tile,profile,11264,3072,true,false,packed,false,zoom);
            LodMesher.Result result=new LodMesher().build(in);
            java.nio.ByteBuffer data=java.nio.ByteBuffer.wrap(result.data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int stride=packed?LodMesher.PACKED_VERTEX_BYTES:LodMesher.VERTEX_BYTES;
            for(float z:new float[]{180,199,219}){
                int count=0;
                int end=result.faceCounts[0]+result.faceCounts[1];
                for(int i=result.faceCounts[0];i<end;i+=4){
                    int j=i*stride;
                    if(Math.abs(data.getFloat(j)-.01f)>.001f)continue;
                    if(data.getFloat(j+4)>64.48f||data.getFloat(j+stride+4)<64.48f)continue;
                    if(data.getFloat(j+8)<z||data.getFloat(j+2*stride+8)>z)continue;
                    ++count;
                }
                if(count!=(zoom&&z<208?1:0))throw new AssertionError("Unexpected dry coastal edge at "+z+": "+count);
            }
        }
    }

    public static void main(String[] args)throws Exception{
        initializeBlocks();Random random=new Random(0x6865696768747332L);LodMesher a=new LodMesher(),b=new LodMesher();long bytes=0,packedVertices=0;
        dryContactCheck();
        for(int scene=0;scene<180;++scene){
            int level=scene%15,tx=random.nextInt(33)-16,tz=random.nextInt(33)-16;
            LodStore store=fixture(random,level,tx,tz);LodTile tile=store.getOrCreate(level,tx,tz,0);
            if(scene>=150){
                Arrays.fill(tile.flags,(byte)0);tile.known=tile.exact=tile.waterCells=0;
                int count=scene%2==0?256:4,id=scene%2==0?8:Block.grass.blockID;
                for(int i=0;i<count;++i)tile.setCell(i,64,0xff445566,0xff554433,id<<4,Block.dirt.blockID<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));
                if(LodMesher.captureHeights(store,tile).interior!=null)throw new AssertionError("Ocean/sparse tile lost the cheap path");
            }
            int ax=random.nextBoolean()?-262144:131072,az=random.nextBoolean()?-131072:262144;boolean indexed=scene%3!=0;
            boolean flat=scene%7==0;
            LodMesher.Input original=new LodMesher.Input(store,tile,LodMesher.gatherEdges(store,tile),ax,az,indexed,flat);
            LodMesher.Heights heights=LodMesher.captureHeights(store,tile);
            LodMesher.Input cached=new LodMesher.Input(store,tile,heights,ax,az,indexed,flat);
            LodMesher.Input packed=indexed?new LodMesher.Input(store,tile,heights,ax,az,true,flat,true):null;
            for(Field field:LodMesher.Input.class.getDeclaredFields())if(field.getType().isArray()){
                field.setAccessible(true);
                if(!Objects.deepEquals(field.get(original),field.get(cached)))
                    throw new AssertionError("Snapshot differs: scene="+scene+" field="+field.getName());
            }
            for(LodTile changed:store.tiles.valueCollection())Arrays.fill(changed.height,(short)random.nextInt(320));
            LodMesher.Result first=a.build(original),second=b.build(cached);same(first,second);bytes+=first.data.length;
            for(int v=0;v<second.vertexCount;++v)
                if(second.data[v*LodMesher.VERTEX_BYTES+15]!=level)throw new AssertionError("Wrong vertex level at L"+level);
            if(packed!=null){samePacked(second,b.build(packed));packedVertices+=second.vertexCount;}
        }
        // Absent detached storage must produce identical actual mesh bytes to a
        // formerly populated, now all-zero dense array for every tile orientation.
        for(int level=0;level<=LodMath.MAX_LEVEL;level++) {
            LodStore scene=fixture(random,level,-1,1);LodTile t=scene.get(level,-1,1);
            if(t.hasDetachedStorage())throw new AssertionError("Empty tile allocated");
            LodMesher.Input sparse=new LodMesher.Input(scene,t,LodMesher.gatherEdges(scene,t),0,0,true,false);
            t.setDetached(135,789);t.setDetached(135,0);
            LodMesher.Input dense=new LodMesher.Input(scene,t,LodMesher.gatherEdges(scene,t),0,0,true,false);
            if(sparse.detached!=null || dense.detached==null)throw new AssertionError("Invalid dense reference");
            same(a.build(sparse),b.build(dense));
        }
        // A retained snapshot must not share edges/interior arrays with later captures.
        LodStore store=fixture(random,5,-1,1);LodTile tile=store.getOrCreate(5,-1,1,0);
        LodMesher.Heights first=LodMesher.captureHeights(store,tile);float[] saved=first.interior.clone();
        for(LodTile changed:store.tiles.valueCollection())Arrays.fill(changed.height,(short)123);
        LodMesher.Heights second=LodMesher.captureHeights(store,tile);
        if(first.interior==second.interior||first.edges==second.edges||!Arrays.equals(saved,first.interior))throw new AssertionError("Snapshot aliases a later capture");
        System.out.println("PASS: 180 captures across every level, negative coordinates, unknown/coarser/finer data, water, snow, trunks and flat mode; "+bytes+" mesh bytes identical after source edits; ocean/sparse shortcut and independent snapshot lifetimes");
        if(packedVertices==0)throw new AssertionError("No packed vertices tested");
        System.out.println("PASS: "+packedVertices+" indexed vertices preserve positions, RGB and quad materials at 18 bytes per vertex"
                +(LodMesher.DEFER_QUAD_MATERIALS?" with the expected deferred alpha flags":""));
        if(args.length>0&&args[0].equals("--timing"))timing(store,tile);
    }
    static volatile long sink;
    static void capture(LodStore store,LodTile tile,boolean cached){
        LodMesher.Input input=cached?new LodMesher.Input(store,tile,LodMesher.captureHeights(store,tile),0,0,true,false)
                :new LodMesher.Input(store,tile,LodMesher.gatherEdges(store,tile),0,0,true,false);
        sink+=input.height[123]+Float.floatToIntBits(input.edges[2][7]);
    }
    static void timing(LodStore store,LodTile tile){
        java.lang.management.ThreadMXBean cpu=java.lang.management.ManagementFactory.getThreadMXBean();
        if(!cpu.isCurrentThreadCpuTimeSupported())return;
        cpu.setThreadCpuTimeEnabled(true);
        for(int i=0;i<2000;++i)capture(store,tile,(i&1)==0);
        long[] oldTime=new long[5],newTime=new long[5];
        for(int round=0;round<5;++round)for(int order=0;order<2;++order){
            boolean cached=((round+order)&1)==0;long before=cpu.getCurrentThreadCpuTime();
            for(int i=0;i<2000;++i)capture(store,tile,cached);
            (cached?newTime:oldTime)[round]=cpu.getCurrentThreadCpuTime()-before;
        }
        Arrays.sort(oldTime);Arrays.sort(newTime);
        System.out.println("Diagnostic only: median CPU us/capture original="+oldTime[2]/2000000d+" shared-height="+newTime[2]/2000000d+"; five alternating batches of 2000; CPU counters may be quantized; not an FPS result");
    }
}

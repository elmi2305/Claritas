package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.nio.FloatBuffer;
import java.util.*;
import makamys.neodymium.util.FrustumHelper;

/** Drive the actual manager visibility pass, comparing complete results with a fresh uncached oracle. */
public class LodVisibilityStateCheck {
    static Object unsafe;static Method allocate;
    static <T>T blank(Class<T> type)throws Exception{return type.cast(allocate.invoke(unsafe,type));}
    static Field field(Class<?> type,String name)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);return f;}
    static void put(Object target,String name,Object value)throws Exception{field(target.getClass(),name).set(target,value);}
    static long number(Object target,String name)throws Exception{return ((Number)field(target.getClass(),name).get(target)).longValue();}
    static class Probe extends FrustumHelper {
        int calls;double boundary=120;
        boolean expected(double x,double z,double endZ){return x<=boundary&&endZ>=32&&z<2000;}
        @Override public boolean testAABB(double x,double y,double z,double endX,double endY,double endZ){++calls;return expected(x,z,endZ);}
    }
    static LodTile tile(int i){LodTile t=new LodTile(i%4,i%16-8,i/16+2);t.gpuVertexCount=4*(i%3+1);t.meshMinY=40;t.meshMaxY=60;t.covered=i%7==0;return t;}
    static TerrainHorizon skyline(int extra){TerrainHorizon h=new TerrainHorizon();h.reset(0,70,0);h.add(-32,48,64,0,120+extra);return h;}
    @SuppressWarnings("unchecked") static void oracle(LodManager manager,List<LodTile> tiles,Probe probe,TerrainHorizon horizon,boolean cull)throws Exception {
        List<LodTile> expected=new ArrayList<>();int vertices=0;
        for(LodTile t:tiles){int size=LodMath.tileSizeBlocks(t.level);double x=t.tx*(double)size,z=t.tz*(double)size;
            if(t.covered||t.gpuVertexCount<=0||!probe.expected(x,z,z+size))continue;
            if(cull&&horizon.hidden(x,z,size,t.meshMinY-2,t.meshMaxY+2))continue;
            expected.add(t);vertices+=t.gpuVertexCount;
        }
        if(!expected.equals(field(LodManager.class,"visible").get(manager)))throw new AssertionError("Cached visibility differs from uncached oracle");
        if(number(manager,"statDrawnTiles")!=expected.size()||number(manager,"statDrawnVertices")!=vertices)throw new AssertionError("Reused draw statistics are stale");
    }
    static void settle(LodManager manager,LodVisibilityState state,boolean cull)throws Exception {
        long before=state.reuses;
        for(int frame=0;frame<10000&&state.reuses==before;frame++){put(manager,"frameWorkNanos",0L);manager.updateVisibility(cull);}
        if(state.reuses==before)throw new AssertionError("Deferred horizon work never finished");
    }
    public static void main(String[] args)throws Exception {
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        LodManager manager=blank(LodManager.class);Probe probe=new Probe();LodFrustumCache frustum=new LodFrustumCache(probe);
        FloatBuffer matrix=FloatBuffer.allocate(16);for(int i=0;i<16;i++)matrix.put(i,i%5==0?1:0);frustum.update(matrix,matrix,0,70,0,0);
        LodVisibilityState state=new LodVisibilityState();List<LodTile> tiles=new ArrayList<>();for(int i=0;i<256;i++)tiles.add(tile(i));TerrainHorizon horizon=skyline(0);
        LodLongSet drawKeys=new LodLongSet();
        for(LodTile tile:tiles)drawKeys.add(tile.key);
        put(manager,"drawTileKeys",drawKeys);
        put(manager,"frustumCache",frustum);put(manager,"visibilityState",state);put(manager,"drawTiles",tiles);
        put(manager,"visible",new ArrayList<LodTile>());put(manager,"previousVisible",new ArrayList<LodTile>());put(manager,"horizon",horizon);put(manager,"camY",70d);
        put(manager,"interFrameWorkLimit",Long.MAX_VALUE);
        boolean cull=true;settle(manager,state,cull);oracle(manager,tiles,probe,horizon,cull);
        long maskVisibility=number(manager,"visibilityRevision");
        put(manager,"drawMaskRevision",1L);put(manager,"drawTilesRevision",1L);manager.updateVisibility(cull);
        if(number(manager,"visibilityRevision")<=maskVisibility)throw new AssertionError("Changed quadrant coverage reused stale GPU commands");
        LodTile unpublished=new LodTile(0,-512,-512);unpublished.gpuVertexCount=4;
        long priorBuilds=state.builds;
        manager.drawGeometryChanged(unpublished,0,0);manager.updateVisibility(cull);
        LodTile relocated=tiles.get(1);++relocated.gpuLayoutRevision;
        manager.drawGeometryChanged(relocated,relocated.gpuVertexCount,relocated.meshBoundsRevision);
        manager.updateVisibility(cull);
        if(state.builds!=priorBuilds)throw new AssertionError("Unpublished upload or address relocation invalidated visibility");
        int calls=probe.calls;for(int i=0;i<10000;i++)manager.updateVisibility(cull);
        if(probe.calls!=calls)throw new AssertionError("Unchanged whole-list result repeated per-tile work");
        Random random=new Random(72190411);long draw=1;
        for(int step=0;step<500;step++){
            LodTile t=tiles.get(random.nextInt(tiles.size()));
            switch(step%9){
                case 0 -> {t.covered=!t.covered;put(manager,"drawTilesRevision",++draw);}
                case 1 -> {int old=t.gpuVertexCount;t.gpuVertexCount=old==0?12:0;++t.gpuLayoutRevision;manager.drawGeometryChanged(t,old,t.meshBoundsRevision);}
                case 2 -> {
                    long old=t.meshBoundsRevision;
                    t.publishMeshBounds(0,0,t.meshMinY,30+random.nextInt(200),null);
                    ++t.gpuLayoutRevision;manager.drawGeometryChanged(t,t.gpuVertexCount,old);
                }
                case 3 -> {probe.boundary=random.nextInt(600)-200;matrix.put(0,matrix.get(0)+.125f);frustum.update(matrix,matrix,0,70,0,0);}
                case 4 -> {horizon.reset(0,70,0);horizon.add(-32,48,64,0,80+random.nextInt(100));}
                case 5 -> {horizon=skyline(random.nextInt(50));put(manager,"horizon",horizon);}
                case 6 -> cull=!cull;
                case 7 -> {Collections.shuffle(tiles,random);put(manager,"drawTilesRevision",++draw);}
                case 8 -> {tiles.set(random.nextInt(tiles.size()),tile(random.nextInt(256)));put(manager,"drawTilesRevision",++draw);}
            }
            settle(manager,state,cull);oracle(manager,tiles,probe,horizon,cull);
        }
        horizon=skyline(10);put(manager,"horizon",horizon);long before=state.reuses;
        for(int frame=0;frame<5;frame++){put(manager,"frameWorkNanos",4_500_000L);manager.updateVisibility(true);}
        if(state.reuses!=before||number(manager,"horizonQueriesDeferred")==0)throw new AssertionError("Deferred queries incorrectly froze visibility");
        settle(manager,state,true);oracle(manager,tiles,probe,horizon,true);

        LodTile shifted=new LodTile(2,0,4);shifted.gpuVertexCount=4;
        shifted.publishMeshBounds(0,0,40,60,new float[]{5,40,260,9,60,264});
        horizon=new TerrainHorizon();horizon.reset(0,70,0);horizon.add(-8,48,16,0,150);
        put(manager,"horizon",horizon);put(manager,"drawTiles",List.of(shifted));
        drawKeys.clear();drawKeys.add(shifted.key);put(manager,"drawTilesRevision",++draw);
        probe.boundary=120;matrix.put(0,matrix.get(0)+.125f);frustum.update(matrix,matrix,0,70,0,0);
        settle(manager,state,true);
        if(number(manager,"statDrawnTiles")!=0)throw new AssertionError("Initial occlusion witness is visible");
        long old=shifted.meshBoundsRevision;
        shifted.publishMeshBounds(0,0,40,60,new float[]{48,40,260,52,60,264});
        manager.drawGeometryChanged(shifted,4,old);
        settle(manager,state,true);
        if(number(manager,"statDrawnTiles")!=1)throw new AssertionError("Equal-count mesh with changed horizontal bounds stayed hidden");

        TerrainHorizon ridges=new TerrainHorizon();
        ridges.reset(0,70,0);
        ridges.add(-32,48,16,0,150,1);
        ridges.add(16,48,16,0,150,2);
        LodTile left=new LodTile(2,-2,4),right=new LodTile(2,2,4);
        left.gpuVertexCount=right.gpuVertexCount=4;
        left.publishMeshBounds(0,0,40,60,new float[]{-130,40,292,-125,60,296});
        right.publishMeshBounds(0,0,40,60,new float[]{125,40,292,130,60,296});
        put(manager,"horizon",ridges);
        put(manager,"drawTiles",List.of(left,right));
        put(manager,"drawTilesRevision",++draw);
        probe.boundary=300;matrix.put(0,matrix.get(0)+.125f);frustum.update(matrix,matrix,0,70,0,0);
        settle(manager,state,true);
        if(number(manager,"statDrawnTiles")!=2)throw new AssertionError("Unchecked ridge source hid a tile");
        BitSet ready=new BitSet();ready.set(1,3);
        ridges.updateDrawSources(ready,true);
        settle(manager,state,true);
        if(number(manager,"statDrawnTiles")!=0)throw new AssertionError("Validated ridges failed to hide both tiles");
        long proofs=number(manager,"horizonQueriesBuilt");
        ready.clear(1);ridges.updateDrawSources(ready,false);
        settle(manager,state,true);
        if(!List.of(left).equals(field(LodManager.class,"visible").get(manager)))
            throw new AssertionError("An unavailable native source affected the wrong screen sector");
        ready.set(1);ridges.updateDrawSources(ready,true);
        settle(manager,state,true);
        if(number(manager,"statDrawnTiles")!=0 || number(manager,"horizonQueriesBuilt")!=proofs)
            throw new AssertionError("Readiness changes did not reuse the geometric proof");
        System.out.println("PASS: stable visibility, 500 oracle comparisons, deferred proofs and equal-count horizontal changes");
    }
}

package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.nio.IntBuffer;
import java.util.*;

/** Real grouping/release/layout dependencies: hidden mutations cannot rebuild stable visible groups. */
public class LodGpuDrawStateCheck {
    static Object unsafe;static Method allocate;
    static <T>T blank(Class<T> type)throws Exception{return type.cast(allocate.invoke(unsafe,type));}
    static void set(Object o,String name,Object value)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);f.set(o,value);}
    static Object get(Object o,String name)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(o);}
    static void require(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        LodGpu gpu=blank(LodGpu.class);LodGpuDrawState state=new LodGpuDrawState();set(gpu,"drawState",state);
        ArrayList<LodGpu.Page> pages=new ArrayList<>();for(int i=0;i<3;i++)pages.add(new LodGpu.Page(i,512,0,0));
        set(gpu,"pages",pages);set(gpu,"originPool",new ArrayList<>());
        set(gpu,"previousOrigins",new ArrayList<>());
        LodTile a=new LodTile(0,0,0),b=new LodTile(0,1,0),hidden=new LodTile(0,2,0);List<LodTile> all=List.of(a,b,hidden);
        for(int i=0;i<3;i++){LodTile tile=all.get(i);tile.gpuResidentIndex=i;tile.gpuPage=i;tile.gpuFirstVertex=pages.get(i).ranges.allocate(4);tile.gpuVertexCount=4;}
        set(gpu,"resident",new ArrayList<>(all));set(gpu,"used",12);set(gpu,"capacity",3*512);
        Method groups=LodGpu.class.getDeclaredMethod("prepareGroups",List.class,long.class);groups.setAccessible(true);
        Method layout=LodGpu.class.getDeclaredMethod("publishLayout",LodTile.class,LodMesher.Result.class);layout.setAccessible(true);
        List<LodTile> visible=List.of(a,b);groups.invoke(gpu,visible,1L);
        for(int i=0;i<10000;i++)groups.invoke(gpu,visible,1L);
        require(gpu.originGroupBuilds==1&&gpu.originGroupReuses==10000,"Unchanged grouping was rebuilt");
        LodMesher.Input input=blank(LodMesher.Input.class);set(input,"anchorX",8192);LodMesher.Result result=new LodMesher.Result(input,new byte[0],4,0,20);
        long revision=state.geometryRevision;layout.invoke(gpu,hidden,result);groups.invoke(gpu,visible,1L);
        require(state.geometryRevision==revision&&gpu.originGroupBuilds==1,"Hidden upload invalidated visible groups");
        layout.invoke(gpu,b,result);groups.invoke(gpu,visible,1L);
        require(state.geometryRevision>revision&&gpu.originGroupBuilds==2,"Visible layout did not invalidate groups");
        List<?> pool=(List<?>)get(gpu,"originPool");require((int)get(pool.get(1),"x")==8192,"Changed origin remained cached");
        gpu.release(a);visible=List.of(b);groups.invoke(gpu,visible,2L);
        require(a.gpuResidentIndex==-1&&hidden.gpuResidentIndex==0,"Release did not update the moved resident index");
        require((int)get(gpu,"originCount")==1&&grouped(gpu).equals(visible),"Released visibility retained a stale tile");
        revision=state.geometryRevision;state.changed(new LodTile(b.level,b.tx,b.tz));require(state.geometryRevision==revision,"Equal raw key aliased a different GPU tile");
        groups.invoke(gpu,List.of(hidden,b),3L);require(gpu.originGroupBuilds==4,"New visibility did not rebuild hidden geometry");
        groups.invoke(gpu,List.of(b,hidden),4L);require(grouped(gpu).get(0)==b,"Visibility order remained cached");
        groups.invoke(gpu,List.of(),5L);require((int)get(gpu,"originCount")==0&&grouped(gpu).isEmpty(),"Empty view retained groups");
        revision=state.geometryRevision;state.changed(b);require(state.geometryRevision==revision,"Empty membership still considered an old tile visible");
        state.clear();groups.invoke(gpu,List.of(b),5L);require(grouped(gpu).equals(List.of(b)),"Reset reused stale membership");
        checkCommandCache(gpu,state,groups,b,hidden);
        checkNewlyDrawable(gpu,state,groups,b);
        checkWaterRange(gpu,groups,layout,b);
        System.out.println("PASS: 10000 stable views reuse groups; actual hidden/visible layout publication, release, key replacement, view order, empty view and reset preserve exact dependencies");
    }

    private static List<LodTile> grouped(LodGpu gpu)throws Exception{
        List<LodTile> tiles=new ArrayList<>();
        for(Object item:(List<?>)get(gpu,"originPool"))tiles.addAll(((LodGpu.OriginGroup)item).tiles);
        require(tiles.size()==(int)get(gpu,"groupedTileCount"),"Wrong grouped tile count");
        return tiles;
    }

    private static void checkCommandCache(LodGpu gpu,LodGpuDrawState state,Method groups,LodTile first,LodTile second)throws Exception{
        set(gpu,"drawRegion",new LodFaceRegion());set(gpu,"uploadedCommandStream",-1L);
        Method assemble=LodGpu.class.getDeclaredMethod("assembleDrawCommands",double.class,float.class,double.class,boolean.class,long.class);
        assemble.setAccessible(true);
        List<LodTile> visible=List.of(first,second);
        groups.invoke(gpu,visible,6L);
        build(gpu,assemble,6,first.gpuFirstVertex,second.gpuFirstVertex);
        require(gpu.commandGroupBuilds==2,"First stream omitted a command group");
        long groupings=gpu.originGroupBuilds;
        long membership=state.membershipRevision;

        first.gpuFirstVertex=8;state.changed(first);
        require(state.membershipRevision==membership,"A new GPU range was treated as an origin change");
        groups.invoke(gpu,visible,6L);
        build(gpu,assemble,6,8,second.gpuFirstVertex);
        require(gpu.originGroupBuilds==groupings,"A range-only change rebuilt grouping");
        require(gpu.commandGroupBuilds==3&&gpu.commandGroupReuses==1,"A range change invalidated the other page");

        groups.invoke(gpu,List.of(second,first),7L);
        build(gpu,assemble,7,second.gpuFirstVertex,8);
        require(gpu.commandGroupBuilds==3&&gpu.commandGroupReuses==3,"A group reorder rebuilt unchanged commands");

        first.drawCoverageMask=0x00ff;
        groups.invoke(gpu,List.of(second,first),8L);
        build(gpu,assemble,8,second.gpuFirstVertex);
        require(gpu.commandGroupBuilds==4&&gpu.commandGroupReuses==4,"Partial coverage left an indirect range active");
        require(!(boolean)assemble.invoke(gpu,0d,175f,0d,false,8L),"An unchanged stream was packed again");

        first.drawCoverageMask=LodDrawSelection.FULL_DRAW_MASK;
        first.gpuFaceCounts=new int[]{0,4,0,0,0,0,0};
        float x=-first.gpuAnchorX,z=-first.gpuAnchorZ;
        first.gpuBounds=new float[]{x-1,174,z-1,x+1,176,z+1};
        state.changed(first);
        groups.invoke(gpu,List.of(second,first),9L);
        build(gpu,assemble,9,second.gpuFirstVertex,8);
        buildView(gpu,assemble,9,2,false,second.gpuFirstVertex);
        require(gpu.commandGroupBuilds==6,"Crossing one face boundary invalidated unrelated command groups");
        buildView(gpu,assemble,9,2,true,second.gpuFirstVertex,8);
        if(LodGpu.INTERSECT_FACE_REGIONS)
            require(gpu.commandRegionScans==0&&gpu.commandRegionIntersections>0,"Moving draw assembly rescanned the whole mesh list");
    }

    private static void checkNewlyDrawable(LodGpu gpu,LodGpuDrawState state,Method groups,LodTile existing)throws Exception{
        LodTile waiting=new LodTile(0,3,0);
        List<LodTile> visible=List.of(existing,waiting);
        groups.invoke(gpu,visible,10L);
        long membership=state.membershipRevision;
        state.changed(waiting);
        require(state.membershipRevision==membership,"An empty mesh changed draw membership");
        waiting.gpuPage=existing.gpuPage;
        waiting.gpuFirstVertex=32;
        waiting.gpuVertexCount=4;
        waiting.gpuAnchorX=existing.gpuAnchorX;
        waiting.gpuAnchorZ=existing.gpuAnchorZ;
        state.changed(waiting);
        groups.invoke(gpu,visible,10L);
        require(state.membershipRevision>membership&&grouped(gpu).equals(visible),
                "A newly drawable mesh did not enter its visible group");
    }

    private static void checkWaterRange(LodGpu gpu,Method groups,Method layout,LodTile tile)throws Exception{
        LodMesher.Input input=blank(LodMesher.Input.class);
        set(input,"indexed",true);
        set(input,"anchorX",tile.gpuAnchorX);
        byte[] vertices=new byte[8*LodMesher.VERTEX_BYTES];
        java.nio.ByteBuffer mesh=java.nio.ByteBuffer.wrap(vertices).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for(int height:new int[]{63,48})for(int corner=0;corner<4;++corner){
            mesh.putFloat(corner<2?0:1).putFloat(height).putFloat(corner==1||corner==2?1:0);
            mesh.position(mesh.position()+12);
        }
        LodMesher.Result result=new LodMesher.Result(input,vertices,8,48,63);
        List<LodTile> visible=List.of(tile);
        tile.gpuFirstVertex=40;
        tile.gpuVertexCount=8;
        layout.invoke(gpu,tile,result);
        groups.invoke(gpu,visible,11L);
        Method assemble=LodGpu.class.getDeclaredMethod("assembleDrawCommands",double.class,float.class,double.class,boolean.class,long.class);
        assemble.setAccessible(true);
        long groupBuilds=gpu.originGroupBuilds;
        result.waterSurfaceVertices=4;
        layout.invoke(gpu,tile,result);
        groups.invoke(gpu,visible,11L);
        LodGpu.OriginGroup group=(LodGpu.OriginGroup)((List<?>)get(gpu,"originPool")).get(0);
        require(gpu.originGroupBuilds==groupBuilds+1&&group.waterTiles.equals(visible),"Water upload did not enter the surface pass");
        build(gpu,assemble,11,44);
        result.waterSurfaceVertices=0;
        layout.invoke(gpu,tile,result);
        groups.invoke(gpu,visible,11L);
        require(group.waterTiles.isEmpty(),"A replacement left a stale water range");
    }

    private static void build(LodGpu gpu,Method assemble,long revision,int... addresses)throws Exception{
        buildView(gpu,assemble,revision,0,false,addresses);
    }
    private static void buildView(LodGpu gpu,Method assemble,long revision,double x,boolean reflected,int... addresses)throws Exception{
        require((boolean)assemble.invoke(gpu,x,175f,0d,reflected,revision),"Changed draw stream was reused");
        IntBuffer commandWords=(IntBuffer)get(gpu,"drawCommands");
        require(commandWords.remaining()==addresses.length*5,"Unexpected indirect command count");
        for(int i=0;i<addresses.length;++i){
            int at=i*5;
            require(commandWords.get(at)==6&&commandWords.get(at+1)==1&&commandWords.get(at+2)==0
                    &&commandWords.get(at+3)==addresses[i]&&commandWords.get(at+4)==0,"Incorrect cached command");
        }
        set(gpu,"uploadedCommandStream",get(gpu,"commandStream"));
    }
}

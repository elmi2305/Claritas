package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;

/** Page/origin grouping must preserve every tile and never mix equal local offsets from different pages. */
public class LodPageGroupingCheck {
    static void set(Object o,String name,Object value)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);f.set(o,value);}
    static Object get(Object o,String name)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(o);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        LodGpu gpu=(LodGpu)u.getMethod("allocateInstance",Class.class).invoke(f.get(null),LodGpu.class);
        List<LodGpu.Page> pages=new ArrayList<>();for(int i=0;i<4;++i)pages.add(new LodGpu.Page(i,4096,0,0));
        List<Object> pool=new ArrayList<>();set(gpu,"pages",pages);set(gpu,"originPool",pool);
        LodGpuDrawState state=new LodGpuDrawState();set(gpu,"drawState",state);set(gpu,"previousOrigins",new ArrayList<>());
        Method clear=LodGpu.class.getDeclaredMethod("clearOriginGroups"),group=LodGpu.class.getDeclaredMethod("groupOrigins",List.class);clear.setAccessible(true);group.setAccessible(true);
        Random random=new Random(0x67726f757073L);int checked=0;
        for(int iteration=0;iteration<1000;++iteration){
            List<LodTile> input=new ArrayList<>();Map<String,List<LodTile>> expected=new LinkedHashMap<>();
            for(int i=0;i<100;++i){
                LodTile tile=new LodTile(0,i,iteration);tile.gpuPage=random.nextInt(4);tile.gpuFirstVertex=random.nextInt(128)*4;
                tile.gpuVertexCount=i%17==0?0:4;tile.gpuAnchorX=(random.nextInt(3)-1)*8192;tile.gpuAnchorZ=(random.nextInt(3)-1)*8192;
                input.add(tile);if(tile.gpuVertexCount>0)expected.computeIfAbsent(tile.gpuPage+":"+tile.gpuAnchorX+":"+tile.gpuAnchorZ,k->new ArrayList<>()).add(tile);
            }
            clear.invoke(gpu);state.clear();group.invoke(gpu,input);if((int)get(gpu,"originCount")!=expected.size())throw new AssertionError("Group count");
            int index=0,at=0;for(Map.Entry<String,List<LodTile>> entry:expected.entrySet()){
                Object actual=pool.get(index++);String key=get(actual,"page")+":"+get(actual,"x")+":"+get(actual,"z");
                if(!entry.getKey().equals(key)||!entry.getValue().equals(get(actual,"tiles")))throw new AssertionError("Page/origin membership");
                at+=entry.getValue().size();
            }
            if((int)get(gpu,"groupedTileCount")!=at)throw new AssertionError("Incorrect grouped tile count");
            checked+=at;
        }
        System.out.println("PASS: "+checked+" tiles retain page/origin identity, local offsets and stable grouping order over 1000 independent layouts");
    }
}

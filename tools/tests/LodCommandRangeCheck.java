import java.lang.reflect.*;
import java.nio.*;
import java.util.*;

/** Independent span oracle for 16-bit indirect ranges and origin boundaries; no GL calls. */
public class LodCommandRangeCheck {
    static Class<?> gpu;
    static Object instance;
    static Field field(String name)throws Exception{Field f=gpu.getDeclaredField(name);f.setAccessible(true);return f;}
    static void set(String name,Object value)throws Exception{field(name).set(instance,value);}
    static int get(String name)throws Exception{return field(name).getInt(instance);}
    static void add(List<int[]> spans,int first,int count){
        if(count==0)return;
        if(!spans.isEmpty()){
            int[] prior=spans.get(spans.size()-1);
            if(prior[0]+prior[1]==first){prior[1]+=count;return;}
        }
        spans.add(new int[]{first,count});
    }
    public static void main(String[] args)throws Exception{
        gpu=Class.forName("makamys.neodymium.lod.LodGpu");
        Class<?> unsafeClass=Class.forName("sun.misc.Unsafe");Field singleton=unsafeClass.getDeclaredField("theUnsafe");singleton.setAccessible(true);
        // Bypass GL-resource construction; invoke only the pure command builder.
        instance=unsafeClass.getMethod("allocateInstance",Class.class).invoke(singleton.get(null),gpu);
        Method append=gpu.getDeclaredMethod("appendRange",int.class,int.class);append.setAccessible(true);
        Random random=new Random(0x6f726967696eL);int checked=0;
        for(int test=0;test<2000;++test){
            IntBuffer commands=IntBuffer.allocate(100000);set("drawCommands",commands);set("indirectDrawCount",0);set("maxCommandQuads",1);
            int groups=2+random.nextInt(6),nextFirst=0;
            for(int group=0;group<groups;++group){
                int begin=get("indirectDrawCount");set("commandMergeFloor",begin);
                List<int[]> expected=new ArrayList<>();
                int ranges=1+random.nextInt(16);
                for(int r=0;r<ranges;++r){
                    int count=(test==0?65536:random.nextInt(25000))*4;
                    if(random.nextInt(4)==0)nextFirst+=random.nextInt(100)*4;
                    add(expected,nextFirst,count);append.invoke(instance,nextFirst,count);nextFirst+=count;
                }
                List<int[]> actual=new ArrayList<>();
                for(int c=begin;c<get("indirectDrawCount");++c){
                    int at=c*5,indices=commands.get(at),vertices=indices/6*4;
                    if(indices<=0||indices%6!=0||vertices>65536||commands.get(at+1)!=1||commands.get(at+2)!=0||commands.get(at+4)!=0)
                        throw new AssertionError("Invalid indirect command");
                    add(actual,commands.get(at+3),vertices);++checked;
                }
                if(expected.size()!=actual.size())throw new AssertionError("Range count/origin boundary mismatch");
                for(int i=0;i<expected.size();++i)if(!Arrays.equals(expected.get(i),actual.get(i)))throw new AssertionError("Lost or shifted vertex span");
            }
        }
        System.out.println("PASS: "+checked+" commands preserve ordered vertex spans and origin boundaries across 2000 randomized cases");
    }
}

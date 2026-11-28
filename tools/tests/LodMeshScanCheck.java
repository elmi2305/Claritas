package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Real scheduler with no schedulable tiles: deadlines must yield and resume, not rescan a prefix. */
public class LodMeshScanCheck {
    static LodManager manager;
    static Field field(String name)throws Exception{Field f=LodManager.class.getDeclaredField(name);f.setAccessible(true);return f;}
    static void set(String name,Object value)throws Exception{field(name).set(manager,value);}
    static int cursor()throws Exception{return field("meshScanCursor").getInt(manager);}
    static boolean dirty()throws Exception{return field("meshInputsNeedWork").getBoolean(manager);}
    static Method request,wake;
    static int finishPass()throws Exception{
        int yields=0,previous=cursor();
        do{request.invoke(manager,50_000L);int current=cursor();if(current!=0&&current<=previous)throw new AssertionError("Mesh scan did not advance");previous=current;
            if(++yields>10000)throw new AssertionError("Mesh scan never completed");
        }while(cursor()!=0);return yields;
    }
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        manager=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(f.get(null),LodManager.class);
        set("gpuReady",true);set("meshInputsNeedWork",true);set("blockedRefinement",new LodLongSet());set("meshInFlight",new AtomicInteger());set("loadingPreviewWork",List.of());
        LodTile tile=new LodTile(0,0,0);List<LodTile> many=Collections.nCopies(100_000_000,tile);set("workLeaves",many);
        request=LodManager.class.getDeclaredMethod("requestMeshes",long.class);request.setAccessible(true);
        wake=LodManager.class.getDeclaredMethod("wakeMeshRequests");wake.setAccessible(true);
        request.invoke(manager,50_000L);
        if(cursor()<=0||cursor()>=many.size())throw new AssertionError("Ineligible scan ignored its deadline");
        wake.invoke(manager);int yields=finishPass();
        if(!dirty())throw new AssertionError("A wake during a partial pass was lost");
        yields+=finishPass();if(dirty())throw new AssertionError("Unchanged pass kept scanning forever");
        tile.known=tile.exact=256;tile.meshedVersion=-1;tile.lastMeshBuildMs=49_990;
        set("workLeaves",Collections.nCopies(1000,tile));wake.invoke(manager);finishPass();
        long retry=field("nextMeshWorkMs").getLong(manager),minimum=field("MESH_REBUILD_MIN_MS").getLong(null);
        if(retry!=tile.lastMeshBuildMs+minimum)throw new AssertionError("Retry deadline was lost across the scan");
        System.out.println("PASS: deadline-limited scan resumes over 100000000 ineligible entries; "+yields+" yields; mid-pass wake and retry deadline retained");
    }
}

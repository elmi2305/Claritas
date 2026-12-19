package makamys.neodymium.benchmark;
import java.lang.reflect.*;
import java.util.*;
import net.minecraft.src.*;

/** Exercise actual validation dispatch: single-view must not skip an explicitly requested travel route. */
public class BenchmarkStressDispatchCheck {
    static Field field(String name)throws Exception{Field f=RendererBenchmark.class.getDeclaredField(name);f.setAccessible(true);return f;}
    public static void main(String[] args)throws Exception {
        System.setProperty("btw.benchmark.visualOnly","true");
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);Object unsafe=f.get(null);Method allocate=u.getMethod("allocateInstance",Class.class);
        Minecraft mc=(Minecraft)allocate.invoke(unsafe,Minecraft.class);mc.gameSettings=(GameSettings)allocate.invoke(unsafe,GameSettings.class);
        Properties settings=(Properties)field("config").get(null);settings.setProperty("visualStress","true");settings.setProperty("validationZoom","true");
        Method finish=RendererBenchmark.class.getDeclaredMethod("finishValidation",Minecraft.class);finish.setAccessible(true);finish.invoke(null,mc);
        if(field("stressStage").getInt(null)!=0||field("zoomStage").getInt(null)!=-1)throw new AssertionError("Single-view requested travel was skipped before zoom");
        @SuppressWarnings("unchecked") Map<String,Object> report=(Map<String,Object>)field("report").get(null);
        if(!Boolean.TRUE.equals(report.get("stressPassed"))||!report.containsKey("stressInitialEpoch"))throw new AssertionError("Travel route was not initialized");
        field("stressCyclesCompleted").setInt(null,1);
        field("stressReloaded").setBoolean(null,true);
        report.put("stressPassed",false);
        Method repeat=RendererBenchmark.class.getDeclaredMethod("startStress");repeat.setAccessible(true);repeat.invoke(null);
        if(field("stressReloaded").getBoolean(null)||!Boolean.FALSE.equals(report.get("stressPassed")))
            throw new AssertionError("Repeated travel does not reopen, or lost a prior failure");
        Method capture=RendererBenchmark.class.getDeclaredMethod("cycleCapture",String.class,int.class,String.class);capture.setAccessible(true);
        if(!"zoom-0-4x".equals(capture.invoke(null,"zoom",0,"0-4x"))||!"zoom-cycle-2-0-4x".equals(capture.invoke(null,"zoom",1,"0-4x")))
            throw new AssertionError("Capture names collide between cycles");
        field("stressDone").setBoolean(null,true);field("stressStage").setInt(null,-1);finish.invoke(null,mc);
        if(field("stressStage").getInt(null)!=-1||field("zoomStage").getInt(null)!=0)throw new AssertionError("Completed travel restarted or blocked zoom");
        System.out.println("PASS: travel precedes zoom, repeats reset world reopen, and capture names and previous failures survive later cycles");
    }
}

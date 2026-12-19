package makamys.neodymium.benchmark;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import makamys.neodymium.lod.LodManager;
import makamys.neodymium.lod.LodAimTrace;
import makamys.neodymium.lod.LodZoom;
import makamys.neodymium.lod.LodSurfaceSurvey;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/** Disposable-window visual diagnostic, never an automatic accuracy pass.
 * Read the center plus a guard band. Defer PNG encoding until after release. */
final class HorizonAimRoute {
    private record Case(String name,int lens,int dwell,int offset,boolean images){}
    private static final Case[] CASES={
        new Case("first-16",16,2000,0,true),
        new Case("same-heading-64",64,3000,0,true),
        new Case("other-heading-16",16,3000,50,true),
        new Case("other-heading-64",64,2000,-50,true),
        new Case("immediate-turn-64",64,0,130,true),
        new Case("return-64",64,2000,0,true),
        new Case("rezoom-cadence-64",64,500,0,false)
    };
    // Both fresh 64x views have the same 2s dwell. No earlier 16x pass on
    // the first heading. This is a separate diagnostic, not a cadence test.
    private static final Case[] PROFILE={
        new Case("profile-primary-64",64,2000,0,true),
        new Case("profile-oblique-64",64,2000,-50,true),
        new Case("profile-fresh-16",16,2000,50,true),
        new Case("profile-return-64",64,2000,0,true)
    };
    private static final Case[] FILM={
        new Case("film-oblique-64",64,2000,-50,true),
        new Case("film-turn-64",64,0,130,true),
        new Case("film-return-64",64,2000,-50,true),
        new Case("film-fresh-16",16,2000,50,true)
    };
    // One camera, fixed eye, held lens. A four-second sweep at the same
    // projected speed in both lenses, a short pause and a mirrored return.
    private static final Case[] PAN={
        new Case("film-pan-64",64,2000,-50,true),
        new Case("film-pan-16",16,2000,-50,true)
    };
    private static final int[] PAN_TIMES={0,950,3200,5000,6400,6800,7200,7600,8000,
            8200,8400,8600,8800,9000,9200,9400,9600,9800,10000,10200,10400,10600,
            10800,11000,11200,11400,11600,11800,12000,12400,12800,13200,13600,14000,
            14200,14400,14600,14800,15000,15200,15400,15600,15800,16000,16200,16400,
            16600,16800,17000,17200,17400,17600,17800,18000,18400,18800,19600,21000};
    // -1: first rendered frame at the requested lens, not a fixed delay.
    private static final int[] HOLD={0,100,250,500,750,-1,880,950,1000,1100,1230,1500,1750,2000,2500,3200,4000,5000,6000,8000,10000,12000,15000,18000,22000,26000,30000,35000,40000,45000,50000,55000,60000};
    private final boolean control;
    // Start a separate experiment with no earlier depth, color or rim
    // reads. Dense diagnostic captures can swallow several publication
    // windows before the first real sample. Keep all later target times.
    // HOLD has a sentinel (-1), so isn't sorted.
    private static int captureIndex(int target){
        for(int i=0;i<HOLD.length;i++)if(HOLD[i]==target)return i;
        throw new IllegalArgumentException("Missing film observation: "+target);
    }
    private final int firstImage;
    private final boolean deadline;
    private int[] times;
    private StringBuilder timeline;
    private Gaps gaps;
    // Extra attribution is only enabled for an explicit work diagnostic
    // with no framebuffer readbacks. Read JVM counters, not desktop state.
    private static final class Gaps {
        private final java.lang.management.ThreadMXBean thread=java.lang.management.ManagementFactory.getThreadMXBean();
        private final List<java.lang.management.GarbageCollectorMXBean> collectors=java.lang.management.ManagementFactory.getGarbageCollectorMXBeans();
        private final StringBuilder csv=new StringBuilder(256*1024);
        private long previous,cpu,gc;
        private int rows;
        // Only sample this disposable client's render thread, and only
        // after an already missed 50 ms deadline. Persist a bounded
        // category, never a stack, thread name, path or process list.
        private final Thread owner=Thread.currentThread();
        private final StringBuffer stalls=new StringBuffer("sincePressUs,gapAgeUs,sampleCostUs,category\n");
        private volatile long lastBeat,pressed;
        private volatile boolean finished;
        private static String category(StackTraceElement[] stack){
            for(StackTraceElement f:stack){
                String c=f.getClassName();
                if(c.startsWith("org.lwjgl.opengl.Display")||c.startsWith("org.lwjgl.opengl.Windows"))return "display";
                if(c.startsWith("org.lwjgl.opengl"))return "gl";
                if(c.startsWith("org.lwjgl.input"))return "input";
                if(c.startsWith("makamys.neodymium.lod."))return "lod";
                if(c.startsWith("makamys.neodymium.benchmark."))return "diagnostic";
                if(c.startsWith("makamys.neodymium."))return "renderer";
                if(c.startsWith("net.minecraft."))return "vanilla";
                if(c.startsWith("java.io.")||c.startsWith("sun.nio."))return "io";
                if(c.equals("java.lang.Thread")&&f.getMethodName().startsWith("sleep"))return "sleep";
                if(c.contains("Unsafe")&&f.getMethodName().equals("park"))return "park";
            }
            return "other";
        }
        private void sample(){
            long deadline=System.nanoTime()+32_000_000_000L;
            for(int i=0;i<256&&!finished&&System.nanoTime()<deadline;){
                java.util.concurrent.locks.LockSupport.parkNanos(16_000_000);
                long last=lastBeat,t=System.nanoTime(),p=pressed;
                if(last==0||t-last<50_000_000L||finished)continue;
                String kind=category(owner.getStackTrace());
                long done=System.nanoTime();
                if(lastBeat!=last||finished)continue;
                stalls.append((p==0?-1:(t-p)/1000)+","+(t-last)/1000+","+(done-t)/1000+","+kind+"\n");
                ++i;
            }
        }
        Gaps(){
            csv.append("sincePressUs,gapUs,beforeViewUs,afterViewUs,cpuUs,gcMs,usedMiB,active,visible");
            LodManager.benchmarkFrameCosts(csv,true);
            csv.append('\n');
            Thread sampler=new Thread(this::sample,"Claritas disposable gap classifier");
            sampler.setDaemon(true);
            sampler.start();
        }
        void frame(long start,long now,long press,boolean active,boolean visible){
            long threadTime=thread.isCurrentThreadCpuTimeSupported()&&thread.isThreadCpuTimeEnabled()?thread.getCurrentThreadCpuTime():-1;
            long total=0;
            for(int i=0;i<collectors.size();i++)total+=Math.max(0,collectors.get(i).getCollectionTime());
            if(previous!=0&&now-previous>=10_000_000L&&rows<4096){
                Runtime r=Runtime.getRuntime();
                csv.append(press==0?-1:(now-press)/1000).append(',').append((now-previous)/1000)
                    .append(',').append((start-previous)/1000).append(',').append((now-start)/1000)
                    .append(',').append(threadTime<0?-1:(threadTime-cpu)/1000).append(',').append(total-gc)
                    .append(',').append((r.totalMemory()-r.freeMemory())>>20).append(',').append(active?1:0)
                    .append(',').append(visible?1:0);
                LodManager.benchmarkFrameCosts(csv,false);
                csv.append('\n');rows++;
            }
            previous=now;cpu=threadTime;gc=total;
            pressed=press;lastBeat=now;
        }
    }
    private long viewStart;
    private boolean trace(){return cases==PROFILE||film()&&!control;}
    boolean film(){return cases==FILM||immediate||preparedThree||cases==PAN;}
    boolean timedOut(){return press!=0&&System.nanoTime()-press>(times[times.length-1]+5000)*1_000_000L;}
    private final Case[] cases;
    private static final int[] TIMES={0,100,250,500,800,900,970,1000,1250,2000,3200};
    private static final int W=1280,H=720;
    private final IntBuffer pixels;
    private final int[][] wideFrames;
    private final int[][] snapshots;
    private final Path directory;
    private final List<Map<String,Object>> frames=new ArrayList<>();
    private int index,captured;
    private long turn,press,gap;
    private double firstFullMs;
    private int activeFrames,backgroundFrames,notVisibleFrames;
    private long previousFrame,longestGap,gapEnd,pressGap;
    private boolean lastActive,wasActive,isActive;
    private Map<String,Object> before,atPress;

    private final List<List<String>> surveys=new ArrayList<>();
    private final boolean patches;
    private final boolean baseline;
    private final boolean immediate;
    private final boolean preparedThree;
    private float samplePitch;

    float pitch(float base){
        samplePitch=base;
        if(cases==PAN&&press!=0){
            double ms=(System.nanoTime()-press)/1e6;
            double x=Math.max(0,Math.min(1,Math.min((ms-8000)/4000,(18000-ms)/4000)));
            samplePitch=(float)(base-x*64/cases[index].lens);
        }
        return samplePitch;
    }

    HorizonAimRoute(Path directory,boolean profile,String mode,String surface){
        this.directory=directory;control="control".equals(mode);
        deadline="deadline".equals(mode)||"firstLens".equals(mode);
        // First full-size frame with NO earlier readbacks, including
        // during the animation. This is a different measurement from
        // deadline mode: the later 950 ms frame has readback overhead.
        firstImage="firstLens".equals(mode)?captureIndex(-1):deadline?captureIndex(950):0;
        preparedThree="aim3Waves".equals(surface);
        if(deadline&&(!"coldWaves".equals(surface)&&!"waves".equals(surface)&&!preparedThree||profile))
            throw new IllegalArgumentException("Deadline needs a disposable wave film");
        // Fresh direction and zero prep time, without changing post-press
        // timings, trace format, renderer options, or the later reversal.
        immediate="coldWaves".equals(surface);
        boolean pan="panWaves".equals(surface);
        if((immediate||pan||preparedThree)&&(profile||!control&&!deadline&&!"images".equals(mode)))
            throw new IllegalArgumentException("A cold or pan run needs the disposable film route");
        cases=pan?PAN:(immediate||preparedThree)?FILM.clone():profile?PROFILE:control||deadline||"images".equals(mode)?FILM:CASES;
        if(immediate){
            Case first=cases[0];
            cases[0]=new Case(first.name,first.lens,0,first.offset,first.images);
        }else if(preparedThree){
            // Match both dwell arms on the same pose and real lens. The
            // open-water turn remains immediate in both comparisons.
            for(int i=0;i<cases.length;i++){
                Case c=cases[i];
                if(c.dwell>0)cases[i]=new Case(c.name,c.lens,3000,c.offset,c.images);
            }
        }
        // Identical buffer footprint on the no-readback control.
        int[] stamps=pan?PAN_TIMES:film()?java.util.Arrays.copyOfRange(HOLD,firstImage,HOLD.length):TIMES;
        snapshots=new int[stamps.length][W*H];
        boolean wide=pan||immediate||preparedThree||"wideBase".equals(surface)||"waves".equals(surface);
        pixels=BufferUtils.createIntBuffer(wide?1920*1080:W*H);
        wideFrames=wide?new int[stamps.length][]:null;
        if(wide)for(int i=0;i<stamps.length;i++)
            if(pan?stamps[i]>=8000&&stamps[i]%1000==0:wideTime(stamps[i]))wideFrames[i]=new int[1920*1080];
        patches="patches".equals(surface);
        baseline="wideBase".equals(surface);
        if(baseline)LodSurfaceSurvey.benchmarkBaseline(true);
        if(patches||"addresses".equals(surface)){
            if(!film())throw new IllegalArgumentException("Survey only for the film benchmark");
            for(Case c:cases){
                String name=c.name.equals("film-return-64")?"film-oblique-64":c.name;
                try{
                    Path path=Path.of("rc8-addresses",name+".csv");
                    if(java.nio.file.Files.size(path)>32768)throw new IllegalArgumentException("Oversized survey");
                    surveys.add(java.nio.file.Files.readAllLines(path));
                }catch(IOException failure){throw new java.io.UncheckedIOException(failure);}
            }
        }
    }
    private static boolean wideTime(int time){
        return time==0||time==-1||time==950||time==1500||time==3200||time==5000||time==12000||time==60000;
    }
    boolean done(){return index==cases.length;}
    String name(){return cases[index].name;}

    float before(float heading){
        Case c=cases[index];
        if(index>0 && System.nanoTime()-gap<300_000_000L)return heading+cases[index-1].offset;
        if(turn==0){
            LodZoom.benchmark(1);
            LodZoom.benchmarkAim(c.lens);
            before=LodManager.aimStatistics();
            times=cases==PAN?PAN_TIMES:film()?java.util.Arrays.copyOfRange(HOLD,firstImage,
                    index==0?HOLD.length:index==3?22:18):TIMES;
            if(film())timeline=new StringBuilder("targetMs,displayUs,readbackUs,zoom,tier,pending,ready,planned,meshed,drawn,issued,foregroundActive,displayVisible\n");
            if(trace())LodAimTrace.start(c.lens,film()?times:null,wideFrames!=null);
            if(cases==PAN&&trace())LodAimTrace.auditPan();
            if(cases==PAN&&control&&Boolean.getBoolean("neodymium.lod.debugWork"))gaps=new Gaps();
            if(!surveys.isEmpty())LodSurfaceSurvey.start(surveys.get(index),patches);
            turn=System.nanoTime();
        }
        if(press==0 && System.nanoTime()-turn>=c.dwell*1_000_000L){
            atPress=LodManager.aimStatistics();
            press=System.nanoTime();
            if(trace())LodAimTrace.press(press);
            LodZoom.benchmark(c.lens);
        }
        if(gaps!=null)viewStart=System.nanoTime();
        return heading+c.offset;
    }

    boolean capture(){
        // A shared desktop is normal. Observe these states without trying to
        // obtain focus, suppress frames or changing any benchmark deadlines.
        boolean active=Display.isActive(),visible=Display.isVisible();
        if(active)++activeFrames;else ++backgroundFrames;
        if(!visible)++notVisibleFrames;
        long displayTime=System.nanoTime();
        if(gaps!=null)gaps.frame(viewStart,displayTime,press,active,visible);
        if(previousFrame!=0){
            long delta=displayTime-previousFrame;
            if(delta>longestGap){
                longestGap=delta;gapEnd=displayTime;wasActive=lastActive;isActive=active;
            }
            // Include the first frame crossing 1 s. A background transition
            // is descriptive, not grounds to discard or restart the run.
            if(press!=0&&previousFrame-press<=1_000_000_000L)pressGap=Math.max(pressGap,delta);
        }
        lastActive=active;
        previousFrame=displayTime;
        if(press==0)return false;
        Case c=cases[index];
        long now=System.nanoTime();
        double ms=(now-press)/1e6;
        if(firstFullMs==0&&LodZoom.magnification()==c.lens)firstFullMs=ms;
        if(!c.images)return ms>=times[times.length-1];
        if(film()&&!control){
            if(!LodAimTrace.hasDepth(captured))return false;
        }else if(times[captured]<0?LodZoom.magnification()!=c.lens:ms<times[captured])return false;
        Map<String,Object> f=new LinkedHashMap<>();
        f.put("requestedMs",times[captured]);f.put("actualMs",ms);
        f.put("zoom",LodZoom.magnification());
        f.put("foregroundActive",active);f.put("displayVisible",visible);
        if(cases==PAN)f.put("pitch",samplePitch);
        if(!control){
            pixels.clear();
            if(wideFrames!=null&&wideFrames[captured]!=null){
                GL11.glReadPixels(0,0,1920,1080,GL12.GL_BGRA,GL12.GL_UNSIGNED_INT_8_8_8_8_REV,pixels);
                pixels.get(wideFrames[captured]);
                for(int row=0;row<H;row++)
                    System.arraycopy(wideFrames[captured],(row+180)*1920+320,snapshots[captured],row*W,W);
            }else{
                GL11.glReadPixels((1920-W)/2,(1080-H)/2,W,H,GL12.GL_BGRA,GL12.GL_UNSIGNED_INT_8_8_8_8_REV,pixels);
                pixels.get(snapshots[captured]);
            }
        }
        long done=System.nanoTime();
        f.put("readbackFinishedMs",(done-press)/1e6);
        Map<String,Object> stats=LodManager.aimStatistics();
        f.put("aim",stats);
        if(film()){
            boolean ready=LodManager.visualReady();
            f.put("ready",ready);
            timeline.append(times[captured]).append(',').append((now-press)/1000).append(',').append((done-press)/1000)
                    .append(',').append(LodZoom.magnification()).append(',').append(stats.get("aimTier"))
                    .append(',').append(stats.get("zoomPending")).append(',').append(ready)
                    .append(',').append(stats.get("aimTiles")).append(',').append(stats.get("aimReady"))
                    .append(',').append(stats.get("aimInDrawList")).append(',').append(stats.get("aimIssued"))
                    .append(',').append(active).append(',').append(visible).append('\n');
        }
        frames.add(f);
        return ++captured==times.length;
    }

    Map<String,Object> finish()throws IOException{
        Case c=cases[index];
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("lens",c.lens);data.put("offsetDegrees",c.offset);
        data.put("aimMs",(press-turn)/1e6);data.put("requestedAimMs",c.dwell);
        data.put("firstFullLensMs",firstFullMs==0?null:firstFullMs);
        data.put("before",before);data.put("press",atPress);
        data.put("activeFrames",activeFrames);data.put("backgroundFrames",backgroundFrames);
        data.put("displayNotVisibleFrames",notVisibleFrames);data.put("longestFrameGapMs",longestGap/1e6);
        data.put("longestGapEndSincePressMs",gapEnd==0?null:(gapEnd-press)/1e6);
        data.put("longestGapPreviouslyActive",wasActive);data.put("longestGapNowActive",isActive);
        data.put("firstSecondWorstFrameMs",pressGap/1e6);
        data.put("frames",new ArrayList<>(frames));
        data.put("end",LodManager.statistics());
        data.put("readiness",LodManager.readinessDiagnostics());
        if(!surveys.isEmpty())LodSurfaceSurvey.stop();
        if(baseline&&index+1==cases.length)LodSurfaceSurvey.benchmarkBaseline(false);
        LodZoom.benchmark(1);
        if(trace())LodAimTrace.stop(directory,c.name);
        if(film())java.nio.file.Files.writeString(directory.resolve(c.name+"-timeline.csv"),timeline);
        if(gaps!=null){
            gaps.finished=true;
            java.nio.file.Files.writeString(directory.resolve(c.name+"-stalls.csv"),gaps.stalls.toString());
            java.nio.file.Files.writeString(directory.resolve(c.name+"-gaps.csv"),gaps.csv);
            gaps=null;
        }
        if(c.images&&!control){
            BufferedImage image=new BufferedImage(W,H,BufferedImage.TYPE_INT_RGB);
            for(int i=0;i<captured;++i){
                String file=c.name+"-"+(times[i]<0?"full":Integer.toString(times[i]))+".png";
                image.setRGB(0,0,W,H,snapshots[i],W*(H-1),-W);
                ImageIO.write(image,"png",directory.resolve(file).toFile());
                if(wideFrames!=null&&wideFrames[i]!=null){
                    BufferedImage full=new BufferedImage(1920,1080,BufferedImage.TYPE_INT_RGB);
                    full.setRGB(0,0,1920,1080,wideFrames[i],1920*1079,-1920);
                    ImageIO.write(full,"png",directory.resolve(file.replace(".png","-wide.png")).toFile());
                }
                frames.get(i).put("file",file);
            }
        }
        gap=System.nanoTime();
        ++index;captured=0;press=turn=0;firstFullMs=0;
        activeFrames=backgroundFrames=notVisibleFrames=0;previousFrame=longestGap=gapEnd=pressGap=0;
        lastActive=wasActive=isActive=false;
        frames.clear();
        return data;
    }
}
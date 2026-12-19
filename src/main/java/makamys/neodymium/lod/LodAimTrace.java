package makamys.neodymium.lod;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.vector.Matrix4f;
import makamys.neodymium.renderer.WorldCurvature;
import static makamys.neodymium.lod.LodMath.*;

/**
 * Disposable HorizonAimRoute only. The trace observes existing work; none of
 * these measurements feed back into admission, readiness or promotion.
 * All rows use microseconds after turn. Zero = not observed.
 */
public final class LodAimTrace {
    static volatile LodAimTrace active;
    private static final int[] DEPTH_TIMES={840,960,1230,1970,3160};
    private final int[] times;
    private final java.nio.ByteBuffer[] fields;
    private final long start=System.nanoTime();
    private final ThreadMXBean bean=ManagementFactory.getThreadMXBean();
    private final long renderThread=Thread.currentThread().getId();
    private final FloatBuffer depth;
    private final java.nio.ByteBuffer[] wideFields;
    private final List<Row> rows=new ArrayList<>();
    private final LodLongMap<Row> tiles=new LodLongMap<>();
    private final Map<Long,Sample> samples=new ConcurrentHashMap<>();
    private final StringBuilder phases=new StringBuilder("time,render,density,mesh,io,server,densityCount,meshCount,queueGen,queueMain,queueGPU,workers,applied,issued,deferrals,extra,tier\n");
    private final StringBuilder frontier=LodWorkTrace.ENABLED
            ?new StringBuilder("us,resident,edge,source,current,notShown,shown\n"):null;
    private int frontierLimit;
    private final StringBuilder pump=LodWorkTrace.ENABLED
            ?new StringBuilder("us,ridge,startUs,preUploadUs,earlySamplesUs,submissions,flight,waiting,lateUs,applied,first,publications,bridges\n"):null;
    void pump(boolean ridge,long initial,long uploaded,long advanced,long submitted,int inFlight,
              boolean waiting,long last,long applied,long first,long publication,long bridges){
        if(pump==null||press==0)return;
        long now=(System.nanoTime()-press)/1000;
        if(now<0||now>1_800_000L)return;
        pump.append(now).append(',').append(ridge?1:0).append(',').append(initial/1000).append(',')
                .append(uploaded/1000).append(',').append(advanced/1000).append(',').append(submitted).append(',')
                .append(inFlight).append(',').append(waiting?1:0).append(',').append(last/1000).append(',')
                .append(applied).append(',').append(first).append(',').append(publication).append(',').append(bridges).append('\n');
    }
    private final StringBuilder hits=new StringBuilder("time,total,empty,unknown,aimed,elapsed");
    private long press,lastCpu,lastView=-1;
    private boolean lastFull;
    private int captured;
    private final int lens;
    private LodAimTrace(int lens,int[] film,boolean wide){
        depth=BufferUtils.createFloatBuffer(wide?1920*1080:960*540);
        wideFields=wide&&film!=null?new java.nio.ByteBuffer[film.length]:null;
        if(wideFields!=null)for(int i=0;i<wideFields.length;i++)wideFields[i]=java.nio.ByteBuffer.allocate(240*135*8);
        this.lens=lens;
        this.times=film==null?DEPTH_TIMES:film.clone();
        this.fields=film==null?null:new java.nio.ByteBuffer[film.length];
        if(fields!=null)for(int i=0;i<fields.length;i++)fields[i]=java.nio.ByteBuffer.allocate(240*135*8);
        for(int l=0;l<=MAX_LEVEL;l++)hits.append(",L").append(l);
        hits.append('\n');
        cpu(0,0,0,0,0,0,0);
    }
    public static void start(int lens,int[] film,boolean wide){active=new LodAimTrace(lens,film,wide);}
    public static boolean hasDepth(int index){return active!=null&&active.captured==index+1;}
    public static void press(long now){if(active!=null)active.press=now;}
    public static void stop(Path directory,String name)throws IOException{
        LodAimTrace a=active;
        active=null;
        if(a!=null)a.save(directory,name);
    }
    long time(){return (System.nanoTime()-start)/1000;}
    // Disposable camera-motion witness. There is no new production query,
    // draw-order hint, or treatment of a pending mesh as a current one.
    private PanAudit pan;
    public static void auditPan(){
        if(active==null||active.wideFields==null)throw new IllegalStateException("Pan needs a wide trace");
        active.pan=new PanAudit();
    }
    private static final class PanAudit {
        final StringBuilder csv=new StringBuilder("displayUs,targetMs,rawPixels,currentPixels,coarserOverMissingRaw,sky,unknown,drawnRaw,withdrawnUnchanged,restoredUnchanged,invalidatedSource,invalidatedEdge,builds,issued,generated,rawGenerated,rawMismatches\n");
        final StringBuilder changes=new StringBuilder("us,revision,restored,x,z,demand,priorSlot,priorN,requests,same,origin,vertices,independent,source,pressure,root,publishes,parents\n");
        int withdrawn,restored,source,edge,drawn;
        int rawPixels,currentPixels,missing;
        void track(Row r,boolean drawnNow,long us,long revision){
            if(r.tile.level!=0)return;
            if(drawnNow)drawn++;
            if(!r.seenRaw)return;
            if(!r.unchanged()){
                if(r.tile.dataVersion!=r.seenSource)source++;
                else edge++;
                r.seenRaw=false;
                return;
            }
            if(r.inDraw!=drawnNow)LodManager.observeHandoff(changes,r.tile,us,revision,drawnNow);
            if(r.inDraw&&!drawnNow)withdrawn++;
            else if(!r.inDraw&&drawnNow)restored++;
            r.inDraw=drawnNow;
        }
    }
    static final class Row{
        final LodTile tile;
        final int exact;
        final long plan;
        final int rank;
        int issued,builds;
        long eligible,first,last,complete,scheduled,uploaded,published,submitted,full,fresh;
        long staleFrames,blockedFrames,admissionFrames;
        volatile long buildStart,buildEnd;
        final int[] hits;
        Row(LodTile t,long plan,int rank,int count){tile=t;this.plan=plan;this.rank=rank;exact=t.exact;hits=new int[count];}
        boolean inDraw,seenRaw;
        int seenSource,seenMesh,seenBuilds,seenIssued;
        boolean priorShow,lost;
        int sample=-1,gridHits,lastKind=-1,lastLevel=-1,lastVersion=-1;
        boolean unchanged(){
            return seenRaw&&tile.dataVersion==seenSource&&tile.meshInputVersion==seenMesh
                    &&tile.meshedVersion==seenMesh&&tile.hasMesh()&&tile.meshGood&&tile.meshComplete
                    &&tile.isCompleteFor()&&!tile.covered&&builds==seenBuilds&&issued==seenIssued;
        }
        void witness(){
            seenRaw=true;inDraw=true;seenSource=tile.dataVersion;seenMesh=tile.meshedVersion;
            seenBuilds=builds;seenIssued=issued;
        }
    }
    void plan(LodHorizonFocus.Plan plan){
        long now=time();
        for(LodTile t:plan.work){
            if(tiles.get(t.key)!=null)continue; // augmented plan; retain the original lifecycle
            Row r=new Row(t,now,rows.size(),times.length);rows.add(r);tiles.put(t.key,r);
            if(t.isCompleteFor())r.complete=now;
            if(t.hasMesh()&&t.meshGood&&t.meshComplete)r.uploaded=now;
        }
        lastView=-1;
    }
    static final class Sample {
        final LodAimTrace owner;
        final int rank;
        final long issue;
        volatile long io,read,dispatch,worker,gpu,callback,finish,produced,applied,done;
        // Only the opt-in work diagnostic retains every raw request.
        // Wall clock within the sampled film, not CPU service counters.
        volatile long enqueued,claimed,rawDispatch,rawStart,rawEnd,serverStart,serverEnd;
        volatile int atClaim,rawAtClaim;
        boolean directContact;
        volatile boolean saved;
        Sample(LodAimTrace a,int rank,long now){owner=a;this.rank=rank;issue=now;}
        long time(){return owner.time();}
    }
    private static boolean sampled(long key){return (LodKeyHash.mix(key)&31)==0;}
    static Sample sample(long key){
        LodAimTrace a=active;
        return a==null||(!LodWorkTrace.ENABLED&&!sampled(key))?null:a.samples.get(key);
    }
    void issued(LodHorizonFocus.Plan plan,int cx,int cz,long key){
        if(plan==null)return;
        int l=plan.finer(cx,cz,-1);
        if(l<0)return;
        Row r=tiles.get(tileKey(l,cx>>l,cz>>l));
        if(r==null)return;
        long now=time();
        if(r.first==0)r.first=now;
        ++r.issued;r.last=now;
        if(sampled(key)||LodWorkTrace.ENABLED&&l==0){
            Sample event=new Sample(this,r.rank,now);
            if(l==0&&LodWorkTrace.ENABLED)event.directContact=plan.contacts.contains(r.tile);
            samples.put(key,event);
        }
    }
    void eligible(LodTile t,boolean loaded){
        Row r=tiles.get(t.key);
        if(r==null)return;
        if(!loaded){++r.blockedFrames;return;}
        if(r.eligible==0)r.eligible=time();
        ++r.admissionFrames;
    }
    void schedule(LodTile t){
        Row r=tiles.get(t.key);if(r==null)return;
        ++r.builds;
        if(r.scheduled==0)r.scheduled=time();
        if(r.complete==0)r.complete=r.scheduled;
    }
    void upload(LodTile t){
        Row r=tiles.get(t.key);
        if(r!=null&&r.uploaded==0)r.uploaded=time();
    }
    Row row(LodTile t){return tiles.get(t.key);}

    // Disposable wide film witness: did a real first-hit owner fall
    // out of the draw selection? Distinguish a changing source from
    // edge-only work, without inferring this from coarse pixels alone.
    private final StringBuilder owners=new StringBuilder("us,level,x,z,event,lastFrame,pixels,data,input,kind,lod,complete,covered,wave,good,building,mask\n");
    void sampledWrite(LodTile t,LodSample s){
        Row r=tiles.get(t.key);if(r==null)return;
        r.lastKind=s.source;r.lastLevel=s.minLevel;r.lastVersion=t.dataVersion;
    }
    private void track(Row r,long now,boolean live){
        if(r.priorShow==live)return;
        r.priorShow=live;
        if(live&&!r.lost)return;
        r.lost=!live;
        LodTile t=r.tile;
        if(owners.length()>1_000_000)return;
        owners.append(now).append(',').append(t.level).append(',').append(t.tx).append(',').append(t.tz)
                .append(live?",return,":",loss,").append(r.sample<0?-2:times[r.sample]).append(',')
                .append(r.gridHits).append(',').append(t.dataVersion-t.meshedSourceVersion).append(',')
                .append(t.meshInputVersion-t.meshedVersion).append(',').append(t.dataVersion==r.lastVersion?r.lastKind:-1)
                .append(',').append(r.lastLevel).append(',').append(t.isCompleteFor()?1:0).append(',').append(t.covered?1:0)
                .append(',').append(t.waveEdges?1:0).append(',').append(t.meshGood&&t.meshComplete?1:0)
                .append(',').append(t.meshPending?1:0).append(',').append(t.drawCoverageMask).append('\n');
    }

    void frame(LodLongSet published,List<LodTile> visible,long revision,int main,long applied,long issued,long deferrals,boolean extra,int tier){
        long now=time();
        boolean full=LodZoom.magnification()==lens;
        if(pan!=null)pan.drawn=0;
        boolean count=frontier!=null&&press>0&&now-(press-start)/1000<1_800_000L&&frontierLimit<1000;
        int resident=0,edge=0,source=0,current=0,waiting=0,shown=0;
        long elapsed=press>0?now-(press-start)/1000:-1;
        boolean watching=pan==null&&wideFields!=null&&lastView!=revision&&elapsed>=0&&elapsed<=4_000_000L;
        for(Row r:rows){
            LodTile t=r.tile;
            if(r.complete==0&&t.isCompleteFor())r.complete=now;
            if(t.hasMesh()&&t.meshGood&&t.meshComplete){
                if(t.meshedVersion==t.meshInputVersion){if(r.fresh==0)r.fresh=now;}
                else ++r.staleFrames;
            }
            if(watching)track(r,elapsed,published.contains(t.key));
            if(r.published==0&&published.contains(t.key))r.published=now;
            if(pan!=null)pan.track(r,published.contains(t.key),elapsed,revision);
            if(count&&t.level==0&&t.hasMesh()&&t.meshGood&&t.meshComplete){
                resident++;
                boolean live=published.contains(t.key);
                if(live)shown++;
                if(t.meshedVersion==t.meshInputVersion){
                    current++;
                    if(!live)waiting++;
                }else if(t.dataVersion==t.meshedSourceVersion)edge++;
                else source++;
            }
        }
        if(count){
            frontier.append(now-(press-start)/1000).append(',').append(resident).append(',').append(edge)
                    .append(',').append(source).append(',').append(current).append(',').append(waiting)
                    .append(',').append(shown).append('\n');
            frontierLimit++;
        }
        if(lastView!=revision||full!=lastFull){
            for(LodTile t:visible){
                Row r=tiles.get(t.key);
                if(r==null)continue;
                if(r.submitted==0)r.submitted=now;
                if(full&&r.full==0)r.full=now;
            }
            lastView=revision;lastFull=full;
        }
        if(now-lastCpu>=200_000)cpu(now,main,applied,issued,deferrals,extra?1:0,tier);
    }
    // CPU deltas are actual JVM thread CPU time, not elapsed job latency.
    // Only aggregate roles are persisted. No stack frames or thread IDs.
    private void cpu(long now,int main,long applied,long issued,long deferred,int extra,int tier){
        lastCpu=now;
        if(!bean.isThreadCpuTimeSupported()||!bean.isThreadCpuTimeEnabled())return;
        long[] cpu=new long[5];
        int workers=0,mesh=0;
        for(ThreadInfo info:bean.getThreadInfo(bean.getAllThreadIds(),0)){
            if(info==null)continue;
            String n=info.getThreadName();
            int k=info.getThreadId()==renderThread?0:n.equals("LOD density sampler")?1:
                    n.startsWith("Neodymium LOD Mesher")?2:n.startsWith("Neodymium LOD IO")?3:
                    n.equals("Server thread")?4:-1;
            if(k<0)continue;
            if(k==1)++workers;
            if(k==2)++mesh;
            cpu[k]+=Math.max(0,bean.getThreadCpuTime(info.getThreadId()))/1000;
        }
        phases.append(now);
        for(long v:cpu)phases.append(',').append(v);
        phases.append(',').append(workers).append(',').append(mesh).append(',').append(LodGenerator.queued.get())
                .append(',').append(main).append(',').append(LodGenerator.gpuOutstanding()).append(',').append(LodGenerator.activeWorkers())
                .append(',').append(applied).append(',').append(issued).append(',').append(deferred).append(',').append(extra).append(',').append(tier).append('\n');
    }
    // Paired game-depth observations only in an explicitly profiled wide
    // film. This is separate from the no-readback cadence and pan routes.
    private FloatBuffer rimBaseline;
    private StringBuilder rimCsv;
    boolean inspectRims(){
        if(pan!=null||wideFields==null||press==0||captured==times.length)return false;
        int ms=times[captured];
        if(ms!=-1&&ms!=880&&ms!=950&&ms!=1000&&ms!=1500&&ms!=3200&&ms!=5000)return false;
        if(LodZoom.magnification()!=lens||System.nanoTime()-press<ms*1_000_000L)return false;
        var mc=net.minecraft.src.Minecraft.getMinecraft();
        return mc.displayWidth==1920&&mc.displayHeight==1080;
    }
    void beforeRims(){
        if(rimBaseline==null){
            rimBaseline=BufferUtils.createFloatBuffer(1920*1080);
            rimCsv=new StringBuilder("targetMs,actualUs,quads,changed,openBefore,openAfter,closed,closed8px,minX,maxX,minY,maxY\n");
        }
        rimBaseline.clear();
        GL11.glReadPixels(0,0,1920,1080,GL11.GL_DEPTH_COMPONENT,GL11.GL_FLOAT,rimBaseline);
    }
    void afterRims(long quads){
        long time=(System.nanoTime()-press)/1000;
        depth.clear();
        GL11.glReadPixels(0,0,1920,1080,GL11.GL_DEPTH_COMPONENT,GL11.GL_FLOAT,depth);
        int changed=0,old=0,fresh=0,closed=0,grid=0,x0=1920,x1=-1,y0=1080,y1=-1;
        for(int i=0;i<1920*1080;i++){
            float a=rimBaseline.get(i),b=depth.get(i);
            if(a!=b)changed++;
            if(a>=1)old++;
            if(b>=1)fresh++;
            if(a<1||b>=1)continue;
            int x=i%1920,y=i/1920;
            closed++;
            if((x&7)==4&&(y&7)==4)grid++;
            x0=Math.min(x0,x);x1=Math.max(x1,x);
            y0=Math.min(y0,y);y1=Math.max(y1,y);
        }
        rimCsv.append(times[captured]);
        for(long v:new long[]{time,quads,changed,old,fresh,closed,grid,x0,x1,y0,y1})rimCsv.append(',').append(v);
        rimCsv.append('\n');
    }

    // Optional final diagnostic frame only, after all measured deadlines.
    // Save the real camera and coarse active ownership for offline ray
    // reconstruction; never read another framebuffer or drive a decision.
    private byte[] shelfWitness;
    private void witness(Matrix4f m,float ox,float oy,float oz,int ax,int az,List<LodTile> visible){
        var bytes=new java.io.ByteArrayOutputStream();
        try(var out=new java.io.DataOutputStream(bytes)){
            for(float f:new float[]{m.m00,m.m01,m.m02,m.m03,m.m10,m.m11,m.m12,m.m13,
                    m.m20,m.m21,m.m22,m.m23,m.m30,m.m31,m.m32,m.m33,ox,oy,oz,
                    WorldCurvature.radiusAtEye(-oy),WorldCurvature.surfaceRadius(WorldCurvature.radiusAtEye(-oy),-oy)})
                out.writeFloat(f);
            out.writeInt(ax);out.writeInt(az);
            int remaining=4096;
            for(LodTile t:visible){
                if(t.level<3||t.level>9||remaining==0)continue;
                --remaining;
                out.writeInt(t.level);out.writeInt(t.tx);out.writeInt(t.tz);
                out.writeInt(t.drawCoverageMask);out.writeBoolean(t.waveEdges);
                out.writeBoolean(t.meshInputVersion==t.meshedVersion&&t.dataVersion==t.meshedSourceVersion);
                out.writeBoolean(t.surfaceCut!=null);
                if(t.surfaceCut!=null)for(int word:t.surfaceCut.holes)out.writeInt(word);
                for(int k=0;k<256;k++){
                    // Positive = exact resident dry relief; negative = wet.
                    // A missing/empty shelf falls back to marked live data.
                    int v=t.cutFaces==null?0:t.cutFaces.observedHeight8(k);
                    int state=t.topState[k]&65535;
                    out.writeShort(v);
                    out.writeFloat((LodColors.isWaterState(state)?-1:1)*(t.height[k]+LodColors.surfaceOffset(state)));
                }
            }
            shelfWitness=bytes.toByteArray();
        }catch(IOException impossible){throw new AssertionError(impossible);}
    }

    // Optional disposable pan audit only. A coarse 8 px sampling grid
    // misses most one-pixel cracks and cannot distinguish horizon motion
    // from openings under solid depth. Reuse the existing game-only depth
    // readback and classify horizontal sky runs under an earlier hit in
    // the SAME frame. Never alter geometry or the next frame's plan.
    private StringBuilder panEdges;
    private void inspectPan(int target,Matrix4f inv,float ox,float oz,int ax,int az,double rad,double ground,
                            LodLongMap<LodTile> map){
        if(panEdges==null)panEdges=new StringBuilder(
                "ms,x,y,len,below,depth,witnessL,witnessR,witnessA,witnessB\n");
        int[] first=new int[1920];
        int count=0,pixels=0,beyond=0;
        for(int y=1079;y>=0;y--){
            for(int x=0;x<1920;){
                int at=y*1920+x;
                if(depth.get(at)<1){
                    if(first[x]==0)first[x]=y+1;
                    x++;continue;
                }
                if(first[x]==0){x++;continue;}
                int start=x,max=0;
                while(x<1920&&first[x]!=0&&depth.get(y*1920+x)>=1){
                    max=Math.max(max,first[x]-1-y);
                    if(first[x]-1-y>8)beyond++;
                    pixels++;x++;
                }
                if(++count>256)continue;
                int mid=(start+x-1)/2;
                panEdges.append(target).append(',').append(start).append(',').append(1079-y)
                        .append(',').append(x-start).append(',').append(max).append(",run");
                panWitness(inv,ox,oz,ax,az,rad,ground,map,start-1,y);
                panWitness(inv,ox,oz,ax,az,rad,ground,map,x,y);
                panWitness(inv,ox,oz,ax,az,rad,ground,map,mid,y+1);
                panWitness(inv,ox,oz,ax,az,rad,ground,map,mid,y-1);
                panEdges.append('\n');
            }
        }
        panEdges.append(target).append(",-1,-1,").append(pixels).append(',').append(beyond)
                .append(",frame,").append(count).append(",,,\n");
    }

    private void panWitness(Matrix4f inv,float ox,float oz,int ax,int az,double rad,double ground,
                            LodLongMap<LodTile> map,int x,int y){
        panEdges.append(',');
        if(x<0||x>=1920||y<0||y>=1080)return;
        float z=depth.get(y*1920+x);
        if(z>=1)return;
        double u=(x+.5)/960-1,v=(y+.5)/540-1,q=z*2d-1;
        double iw=inv.m03*u+inv.m13*v+inv.m23*q+inv.m33;
        if(!(iw>0))return;
        double dx=(inv.m00*u+inv.m10*v+inv.m20*q+inv.m30)/iw;
        double dz=(inv.m02*u+inv.m12*v+inv.m22*q+inv.m32)/iw;
        if(rad>0){
            double dy=(inv.m01*u+inv.m11*v+inv.m21*q+inv.m31)/iw;
            double r=Math.hypot(dx,dz);
            if(dy+rad<=0||r<=0)return;
            double undo=Math.atan2(r,dy+rad)*ground/r;dx*=undo;dz*=undo;
        }
        int bx=(int)Math.floor(dx-ox)+16*ax,bz=(int)Math.floor(dz-oz)+16*az;
        for(int l=0;l<=MAX_LEVEL;l++){
            LodTile t=map.get(tileKey(l,bx>>(4+l),bz>>(4+l)));
            if(t==null)continue;
            int bit=((bx>>(2+l))&3)+4*((bz>>(2+l))&3);
            if((t.drawCoverageMask&(1<<bit))==0||t.cutAt(bx>>4,bz>>4))continue;
            int cell=((bx>>l)&15)+16*((bz>>l)&15);
            int rim=t.cutFaces==null?0:t.cutFaces.observedHeight8(cell);
            boolean wet=rim<0||t.cutFaces==LodSurfaceCut.Shelf.EMPTY;
            boolean state=LodColors.isWaterState(t.topState[cell]&65535);
            panEdges.append(l).append('/').append(bx).append('/').append(bz).append('/')
                    .append(wet?'W':rim>0?'L':state?'w':'l').append('/')
                    .append(rim).append('/').append(t.height[cell]).append('/')
                    .append(t.fullDraw()?0:t.surfaceCut!=null?2:1).append('/')
                    .append(t.meshInputVersion==t.meshedVersion?1:0);
            return;
        }
    }

    // Before native depth handoff, sample a grid of the center's first LOD
    // surface. Depth quantization and boundary faces make tile attribution
    // approximate; this is not a color, structure or full-readiness verdict.
    void depth(Matrix4f inv,float ox,float oy,float oz,int ax,int az,int w,int h,List<LodTile> visible){
        if(press==0||captured==times.length||w!=1920||h!=1080)return;
        int target=times[captured];
        if((fields==null||target<0)&&LodZoom.magnification()!=lens)return;
        if(target>=0&&System.nanoTime()-press<1_000_000L*target)return;
        java.nio.ByteBuffer field=fields==null?null:fields[captured];
        long now=time();
        if(pan!=null)pan.rawPixels=pan.currentPixels=pan.missing=0;
        depth.clear();
        boolean wide=wideFields!=null;
        int width=wide?1920:960;
        GL11.glReadPixels(wide?0:480,wide?0:270,width,wide?1080:540,GL11.GL_DEPTH_COMPONENT,GL11.GL_FLOAT,depth);
        LodLongMap<LodTile> map=new LodLongMap<>();
        for(LodTile t:visible)map.put(t.key,t);
        int[] hist=new int[MAX_LEVEL+1];int samples=0,sky=0,unknown=0,aimed=0;
        double rad=WorldCurvature.radiusAtEye(-oy),ground=WorldCurvature.surfaceRadius((float)rad,-oy);
        // The original 4px center and a separate 8px full-width field,
        // both from exactly the same frame. Only center hits enter the
        // legacy tile report, so that its units remain comparable.
        int measured=0,centerSky=0,centerUnknown=0,centerAimed=0;int[] centerHist=null;
        for(int pass=0;pass<(wide?2:1);pass++){
          boolean outer=pass==1;
          if(outer){
            measured=samples;centerSky=sky;centerUnknown=unknown;centerAimed=aimed;
            centerHist=hist;hist=new int[MAX_LEVEL+1];
            field=wideFields[captured];
          }
          int step=outer||field==null?8:4,rx=outer?960:480,ry=outer?540:270;
          for(int y=-ry+step/2;y<ry;y+=step)for(int x=-rx+step/2;x<rx;x+=step){
            ++samples;float d=depth.get((y+(wide?540:270))*width+x+width/2);
            if(d>=1){++sky;if(field!=null)field.putLong(0xff00000000000000L);continue;}
            double u=(x+.5)/960,v=(y+.5)/540,q=d*2d-1;
            double iw=inv.m03*u+inv.m13*v+inv.m23*q+inv.m33;
            if(!(iw>0)){++unknown;if(field!=null)field.putLong(0xfe00000000000000L);continue;}
            double dx=(inv.m00*u+inv.m10*v+inv.m20*q+inv.m30)/iw;
            double dz=(inv.m02*u+inv.m12*v+inv.m22*q+inv.m32)/iw;
            if(rad>0){
                double dy=(inv.m01*u+inv.m11*v+inv.m21*q+inv.m31)/iw;
                double r=Math.hypot(dx,dz);
                if(dy+rad<=0||r<=0){++unknown;if(field!=null)field.putLong(0xfe00000000000000L);continue;}
                double undo=Math.atan2(r,dy+rad)*ground/r;dx*=undo;dz*=undo;
            }
            int bx=(int)Math.floor(dx-ox)+16*ax,bz=(int)Math.floor(dz-oz)+16*az;
            boolean found=false;
            for(int l=0;l<=MAX_LEVEL;++l){
                LodTile t=map.get(tileKey(l,bx>>(4+l),bz>>(4+l)));
                if(t==null)continue;
                int bit=((bx>>(2+l))&3)+4*((bz>>(2+l))&3);
                if((t.drawCoverageMask&(1<<bit))==0||t.cutAt(bx>>4,bz>>4))continue;
                ++hist[l];found=true;
                Row row=tiles.get(t.key);
                if(outer&&row!=null&&pan==null){
                    if(row.sample!=captured){row.sample=captured;row.gridHits=0;}
                    row.gridHits++;
                }
                if(!outer&&row!=null){++row.hits[captured];++aimed;}
                if(field!=null){
                    int cell=((bx>>l)&15)+16*((bz>>l)&15);
                    short state=t.topState[cell];
                    // Bits 0/1: plan membership / sampled water; bit 3
                    // marks this format and bit 2 a current complete mesh.
                    boolean current=t.isCompleteFor()&&t.hasMesh()&&t.meshGood&&t.meshComplete
                            &&t.meshedVersion==t.meshInputVersion;
                    if(outer&&pan!=null&&LodZoom.magnification()==lens){
                        if(l==0){
                            pan.rawPixels++;
                            if(current){
                                pan.currentPixels++;
                                if(row!=null&&row.tile==t)row.witness();
                            }
                        }else{
                            // The actual coarser hit is in the old chunk's
                            // X/Z and the previous complete L0 is still
                            // resident, unchanged, but absent from this view.
                            long key=tileKey(0,bx>>4,bz>>4);
                            Row old=tiles.get(key);
                            if(old!=null&&old.unchanged()&&map.get(key)==null)pan.missing++;
                        }
                    }
                    int flags=8|(current?4:0)|(row==null?0:1)|(LodColors.isWaterState(state&65535)?2:0);
                    field.put((byte)l).put((byte)flags).putShort(state).putInt((int)Math.round(Math.hypot(dx,dz)));
                }
                break;
            }
            if(!found){++unknown;if(field!=null)field.putLong(0xfe00000000000000L);}
          }
        }
        if(pan!=null){
            int builds=0,issued=0;
            for(Row row:rows)if(row.tile.level==0){builds+=row.builds;issued+=row.issued;}
            for(long v:new long[]{now-(press-start)/1000,target,pan.rawPixels,pan.currentPixels,pan.missing,
                    sky-centerSky,unknown-centerUnknown,pan.drawn,pan.withdrawn,pan.restored,pan.source,pan.edge,
                    builds,issued,LodGenerator.generated.get(),LodGenerator.isolatedRawSamples.get(),
                    LodGenerator.isolatedRawMismatches.get()})pan.csv.append(v).append(',');
            pan.csv.setCharAt(pan.csv.length()-1,'\n');
        }
        if(LodWorkTrace.ENABLED&&pan!=null&&wide&&target>=6800)
            inspectPan(target,inv,ox,oz,ax,az,rad,ground,map);
        if(LodWorkTrace.ENABLED&&pan==null&&wide&&lens==16&&times[0]==950&&target==12000)
            witness(inv,ox,oy,oz,ax,az,visible);
        if(wide){samples=measured;sky=centerSky;unknown=centerUnknown;aimed=centerAimed;hist=centerHist;}
        hits.append(now).append(',').append(samples).append(',').append(sky).append(',').append(unknown)
            .append(',').append(aimed).append(',').append(time()-now);
        for(int v:hist)hits.append(',').append(v);
        hits.append('\n');++captured;
    }
    void save(Path directory,String name)throws IOException{
        StringBuilder table=new StringBuilder("rank,level,x,z,exact0,plan,eligible,first,last,issued,complete,scheduled,buildStart,buildEnd,uploaded,fresh,published,submitted,full,staleFrames,blocked,admissions,builds");
        for(int t:times)table.append(",hits").append(t);
        table.append('\n');
        for(Row r:rows){
            LodTile t=r.tile;
            table.append(r.rank);
            for(long v:new long[]{t.level,t.tx,t.tz,r.exact,r.plan,r.eligible,r.first,r.last,r.issued,r.complete,r.scheduled,r.buildStart,r.buildEnd,r.uploaded,r.fresh,r.published,r.submitted,r.full,r.staleFrames,r.blockedFrames,r.admissionFrames,r.builds})
                table.append(',').append(v);
            for(int v:r.hits)table.append(',').append(v);
            table.append('\n');
        }
        StringBuilder jobs=new StringBuilder("rank,issue,io,read,saved,dispatch,worker,gpu,callback,finish,produced,applied,done");
        if(LodWorkTrace.ENABLED)jobs.append(",enqueued,claimed,rawDispatch,rawStart,rawEnd,serverStart,serverEnd,contact,poolAtClaim,rawAtClaim");
        jobs.append('\n');
        for(Sample s:samples.values()){
            jobs.append(s.rank);
            for(long v:new long[]{s.issue,s.io,s.read,s.saved?1:0,s.dispatch,s.worker,s.gpu,s.callback,s.finish,s.produced,s.applied,s.done})
                jobs.append(',').append(v);
            if(LodWorkTrace.ENABLED)for(long v:new long[]{s.enqueued,s.claimed,s.rawDispatch,s.rawStart,s.rawEnd,
                    s.serverStart,s.serverEnd,s.directContact?1:0,s.atClaim,s.rawAtClaim})jobs.append(',').append(v);
            jobs.append('\n');
        }
        Files.writeString(directory.resolve(name+"-tiles.csv"),table);
        Files.writeString(directory.resolve(name+"-jobs.csv"),jobs);
        Files.writeString(directory.resolve(name+"-cpu.csv"),phases);
        if(pump!=null)Files.writeString(directory.resolve(name+"-surface-pump.csv"),pump);
        if(frontier!=null)Files.writeString(directory.resolve(name+"-frontier.csv"),frontier);
        if(wideFields!=null&&pan==null)Files.writeString(directory.resolve(name+"-owners.csv"),owners);
        Files.writeString(directory.resolve(name+"-depth.csv"),hits);
        if(pan!=null)Files.writeString(directory.resolve(name+"-pan.csv"),pan.csv);
        if(pan!=null)Files.writeString(directory.resolve(name+"-handoffs.csv"),pan.changes);
        if(panEdges!=null)Files.writeString(directory.resolve(name+"-edges.csv"),panEdges);
        if(rimCsv!=null)Files.writeString(directory.resolve(name+"-rim.csv"),rimCsv);
        if(shelfWitness!=null)Files.write(directory.resolve(name+"-shelves.bin"),shelfWitness);
        Files.writeString(directory.resolve(name+"-press.txt"),Long.toString((press-start)/1000));
        if(fields!=null)try(var out=Files.newOutputStream(directory.resolve(name+"-field.bin"))){
            for(int i=0;i<captured;i++){
                if(fields[i].hasRemaining())throw new IOException("Incomplete center field");
                out.write(fields[i].array());
            }
        }
        if(wideFields!=null)try(var out=Files.newOutputStream(directory.resolve(name+"-wide-field.bin"))){
            for(int i=0;i<captured;i++){
                if(wideFields[i].hasRemaining())throw new IOException("Incomplete full-width field");
                out.write(wideFields[i].array());
            }
        }
    }
}

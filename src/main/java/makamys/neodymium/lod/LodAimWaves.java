package makamys.neodymium.lod;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import makamys.neodymium.renderer.WorldCurvature;
import static makamys.neodymium.lod.LodMath.*;

/**
 * Overlapping, full-frustum surface waves. Range orders jobs inside EACH
 * horizontal sector. A small advancing outer lane runs alongside a faster
 * second wave over the front. Neither waits for a globally complete tier.
 * The heightfield is only a work estimate; no ray can remove coverage.
 */
final class LodAimWaves {
    static final int SECTORS=12;
    // Issue a thin, wide first-contact strip without waiting for the full
    // survey to work from here to the horizon. Every subsequent scan keeps
    // its requests, including both side sectors, and re-probes real data.
    // The extra first scan shares the ordinary address budget. A
    // separate bounded ridge packet can be refunded at later reviews.
    private static final int[] START_MS={0,0,350,520,740,1020,1400,1900};
    private static final int[] COLD_START_MS={0,0,120,260,440,680,1000,1500};
    private static final int[] GROUPS={12,24,64,132,177,218,246,268};
    private static final int[] SUPPORT={36,120,168,216,256,288,320,352};
    private static final int[] DISTANT={24,84,128,168,200,224,248,272};
    private static final int RAW=0,SCOUT=1,OUTER=2;
    // The cold band and new visible contacts are different observations.
    // Counting the band against every EARLY survey cap left two full
    // surveys unable to react to a newly visible slope. Retain the band,
    // then spend the remaining addresses progressively on fresh hits.
    // One full strip gets a turn even on the first overlapping pass;
    // later reviews may refund only misses via reviewedLimit.
    static int rawLimit(int step,int band){
        if(band==0||step==0)return GROUPS[step];
        int total=GROUPS[GROUPS.length-1]-GROUPS[0];
        int remaining=total-band;
        int share=(remaining*(GROUPS[step]-GROUPS[0])+total-1)/total;
        return GROUPS[0]+band+Math.max(SECTORS,share);
    }


    // An uncertainty packet which never intersects a first surface
    // must not permanently displace the normal late detail budget.
    // Only after the initial waves, return that address allowance to
    // real new rises. Never retire a proposal or infer visibility here:
    // existing work, mesh and coverage survive even a missed vote.
    static int reviewedLimit(int step,int band,int witnessed){
        int base=rawLimit(step,band);
        if(step<=3||band==0)return base;
        int unused=Math.max(0,band-witnessed);
        return base+unused*(step-3)/(GROUPS.length-4);
    }

    private static final class Patch {
        final long key;
        final int sector,lane;
        double range,gain;
        double sampledRise;
        Patch(long key,int sector,int lane,double range){
            this.key=key;this.sector=sector;this.lane=lane;this.range=range;
        }
    }
    private static final Comparator<Patch> ORDER=Comparator
            // An uncertain guard is useful, but must not displace the
            // actual visible hillside in its own or the next range band.
            .comparingInt((Patch p)->p.sampledRise>0?0:1)
            .thenComparingDouble(p->-p.sampledRise)
            .thenComparingInt(p->(int)(p.range/(p.lane==RAW?896:p.lane==SCOUT?1024:8192))
                    +(p.lane==SCOUT&&p.gain==0?2:0))
            .thenComparingDouble(p->-p.gain).thenComparingDouble(p->p.range)
            .thenComparingLong(p->p.key);
    private final LodLongMap<Patch> proposals=new LodLongMap<>();
    private final LodLongSet admitted=new LodLongSet();
    private final LodLongSet contacts=new LodLongSet();
    private final LodLongSet observed=new LodLongSet();
    private final List<List<Patch>> sectors=new ArrayList<>();
    private final List<LodTile> near=new ArrayList<>(),survey=new ArrayList<>(),outer=new ArrayList<>();
    private final int[] cursor=new int[3*SECTORS];
    private final WorldCurvature.Position point=new WorldCurvature.Position();
    private int stage,ray,sort,groups,turn;
    private boolean pressingCold,overviewReview;
    private boolean allowFan;
    private int probeRay,measuredSupports;
    private LodReliefFan fan;
    private LodReliefFan.Sweep sweep;
    int measuredSupports(){return measuredSupports;}
    private long since;
    private LodHorizonFocus.Aim aim;

    LodAimWaves(){
        for(int i=0;i<3*SECTORS;i++)sectors.add(new ArrayList<>());
    }

    void reset(LodHorizonFocus.Aim next,long now){
        if(aim==null&&next==null)return;
        since=now;aim=next;stage=groups=0;
        pressingCold=overviewReview=false;
        fan=null;sweep=null;allowFan=false;measuredSupports=0;
        beltSize=beltRead=firstSectors=testedSectors=landSectors=0;
        wetSectors=0;unevenWater=false;waterHeight=waterStart=0;
        near.clear();survey.clear();outer.clear();admitted.clear();
        inBelt.clear();witnessed.clear();
        contacts.clear();observed.clear();
        advance();
    }
    private void advance(){
        ray=sort=turn=probeRay=0;proposals.clear();
        for(List<Patch> s:sectors)s.clear();
        java.util.Arrays.fill(cursor,0);
    }
    boolean due(long now){
        int[] schedule=pressingCold?COLD_START_MS:START_MS;
        return aim!=null&&stage<schedule.length&&now-since>=schedule[stage]*1_000_000L;
    }

    // An immediate press gets the thin first pass. A steady, unzoomed
    // eye still starts with the full survey. Only after 350 ms in that
    // aim may it revisit an agreed dry ridge. Never prime a held pan.
    void begin(boolean immediate){begin(immediate,false);}
    void begin(boolean immediate,boolean overview){
        begin(immediate,overview,false);
    }
    void begin(boolean immediate,boolean overview,boolean probe){
        if(aim==null||stage!=0||ray!=0)return;
        pressingCold=immediate;
        overviewReview=!immediate&&overview&&aim.zoom()>=64;
        // Experimental transects are for a stationary prepared aim only.
        // Immediate presses and held-lens motion retain the direct path.
        allowFan=probe&&overviewReview;
        if(!immediate)stage=1;
    }
    boolean pressingCold(){return pressingCold;}


    // A partial coarse shelf can be a poor estimate of its own first
    // visible chunk. If most sectors agree on a nearby crossing, seed a
    // real full-width band around it before waiting for the next scan.
    // This is a work proposal only. Never infer data, coverage or mesh
    // readiness from the prediction, and keep the ordinary outer budget.
    private final double[] ridge=new double[SECTORS];
    private final long[] belt=new long[112];
    private int beltSize,beltRead,firstSectors,testedSectors,landSectors;
    static boolean enoughLand(int proposals,int dry){
        return Integer.bitCount(proposals&dry)>=7;
    }

    // Distinct L1 addresses are not angular samples. On a nearby slope
    // a whole lens can fit inside five of these tiles, so eight distinct
    // addresses in one row would rule that slope out by construction.
    static boolean compactBand(double width,int neighbors){
        return width>0&&width<=8*32d&&neighbors>=Math.max(4,Math.ceil(.70*width/32));
    }
    static boolean sampledRow(double[] ranges,int count,double row){
        for(int i=0;i<count;i++)if(Math.abs(ranges[i]-row)<=96)return true;
        return false;
    }
    int beltCount(){return beltSize;}
    private static final long FIRST_ARRIVALS=1_350_000_000L;
    boolean feedingBelt(long now){return beltSize>0&&now-since<FIRST_ARRIVALS;}
    boolean openingRaw(long now){
        return aim!=null&&aim.zoom()>=64&&now-since<FIRST_ARRIVALS
                &&(enoughLand(testedSectors,landSectors)||waterStart>0)&&(pressingCold&&stage==0||beltSize>0);
    }
    private final LodLongSet inBelt=new LodLongSet();
    private final LodLongSet witnessed=new LodLongSet();
    private int wetSectors;
    private double waterHeight, waterStart;
    private boolean unevenWater;

    private void waterVote(int sector, double h) {
        if (wetSectors != 0 && Math.abs(waterHeight - h) > .125) unevenWater = true;
        else if (wetSectors == 0) waterHeight = h;
        wetSectors |= 1 << sector;
    }

    private double waterCrossing(double radius) {
        if (!pressingCold || stage != 0 || aim.zoom() < 64 || unevenWater || Integer.bitCount(wetSectors) < 9
                || Math.abs(aim.ry()) > .0001
                || !(aim.px() > 0) || !(aim.py() > 0) || waterHeight >= aim.y()) return 0;
        double len = Math.hypot(aim.fx(), aim.fz());
        if (len < .8) return 0;
        double fx = aim.fx() / len, fz = aim.fz() / len;
        double h = waterHeight - aim.y();
        float eye = WorldCurvature.radiusAtEye(aim.y()), surface = WorldCurvature.surfaceRadius(eye, aim.y());
        if (eye <= 0) {
            double start = -h * (len * aim.py() + aim.fy()) / (len - aim.fy() * aim.py());
            return start >= 1024 && start <= Math.min(6800, radius - 256) ? start : 0;
        }
        double ux = aim.ry() * aim.fz() - aim.rz() * aim.fy();
        double uy = aim.rz() * aim.fx() - aim.rx() * aim.fz();
        double uz = aim.rx() * aim.fy() - aim.ry() * aim.fx();
        if (uy < 0) { ux = -ux; uy = -uy; uz = -uz; }
        double maxD = Math.min(6800, radius - 256);
        for (double d = 1024; d <= maxD; d += 16) {
            WorldCurvature.curveRelative(point, d * fx, h, d * fz, eye, surface);
            double depth = aim.fx() * point.x + aim.fy() * point.y + aim.fz() * point.z;
            if (depth <= 0) continue;
            double v = (ux * point.x + uy * point.y + uz * point.z) * aim.py() / depth;
            if (v >= -1.02) return d;
        }
        return 0;
    }

    /** On a cold open-water zoom, directly cover both the L1/L0 foreground strip and the
     *  connected L3 sea-plane frustum (via batched tile generation) so hidden islands appear immediately. */
    private void proposeWaterSweep(LodStore store, double radius, long now) {
        double start = waterCrossing(radius);
        if (start <= 0) return;
        double h = waterHeight - aim.y(), len = Math.hypot(aim.fx(), aim.fz());
        double fx = aim.fx() / len, fz = aim.fz() / len;
        inBelt.clear();
        for (int row = 0; row < 40; row++) {
            double d = start + 6 + 12 * row;
            if (d > radius) break;
            double half = (d * len + h * aim.fy()) / aim.px();
            int n = Math.min(96, Math.max(SECTORS, (int) Math.ceil(half / 6)));
            for (int j = 0; j <= n; j++) {
                int i = (j & 1) == 0 ? j / 2 : n - j / 2;
                double offset = half * (2d * i / n - 1);
                int x = (int) Math.floor(aim.x() + d * fx + offset * aim.rx());
                int z = (int) Math.floor(aim.z() + d * fz + offset * aim.rz());
                if (!LodWorldBounds.insideChunk(x >> 4, z >> 4) || LodWorldBounds.needsClipping(x & -32, z & -32, 32)) continue;
                long key = tileKey(1, x >> 5, z >> 5);
                if (!admitted.contains(key) && inBelt.add(key)) {
                    if (beltSize == belt.length) { inBelt.remove(key); break; }
                    waterStart = start;
                    belt[beltSize++] = key;
                }
                contacts.add(tileKey(0, x >> 4, z >> 4));
            }
            if (beltSize == belt.length) break;
        }
        // Directly admit the connected L3 frustum out to +5.8 km (up to 104 L3 tile batches)
        // so every island and coastline is generated in real L3 geometry on wave 0.
        double farEnd = Math.min(radius - 256, start + 5800);
        int added = 0;
        for (double d = start; d <= farEnd && added < 104; d += 96) {
            double half = 1.06 * Math.max(64, (d * len + h * aim.fy()) / aim.px());
            int n = Math.max(4, Math.min(48, (int) Math.ceil(half / 48)));
            for (int j = 0; j <= n && added < 104; j++) {
                int i = (j & 1) == 0 ? j / 2 : n - j / 2;
                double offset = half * (2d * i / n - 1);
                int tx = (int) Math.floor(aim.x() + d * fx + offset * aim.rx()) >> 7;
                int tz = (int) Math.floor(aim.z() + d * fz + offset * aim.rz()) >> 7;
                if (LodWorldBounds.needsClipping(tx << 7, tz << 7, 128)) continue;
                long key = tileKey(3, tx, tz);
                if (!admitted.contains(key)) {
                    admit(store, key, SCOUT, now);
                    added++;
                }
            }
        }
    }

    private void proposeBelt(LodStore store, double radius, long now){
        if(!enoughLand(testedSectors,landSectors)){
            proposeWaterSweep(store, radius, now);
            return;
        }
        if(aim.zoom()<64||groups<8)return;
        int count=0;
        double fx=aim.fx(),fz=aim.fz(),length=Math.hypot(fx,fz);
        if(length<.8||!(aim.px()>0))return;
        fx/=length;fz/=length;
        for(LodTile t:near)if(t.level==1){
            double d=(t.tx*32d+16-aim.x())*fx+(t.tz*32d+16-aim.z())*fz;
            if(d>768&&d<6800)ridge[count++]=d;
            if(count==ridge.length)break; // first full-width round of a dense survey
        }
        if(count<8)return;
        java.util.Arrays.sort(ridge,0,count);
        double center=(ridge[(count-1)/2]+ridge[count/2])*.5;
        double margin=Math.min(384,Math.max(96,center*.10));
        int agreed=0;
        for(int i=0;i<count;i++)if(Math.abs(ridge[i]-center)<=margin)agreed++;
        boolean compact=compactBand(2.08*center/(length*aim.px()),agreed);
        if(!compact&&(agreed<8||!enoughLand(firstSectors,landSectors)))return;
        if(allowFan&&radius>center+512)sweep=new LodReliefFan.Sweep(aim,center,radius);
        inBelt.clear();
        // A short guard towards the eye, then extend out past the
        // measured shelf; the apparent interior is often behind it.
        int back=(int)Math.ceil(Math.min(256,Math.max(96,.065*center))/32);
        int front=Math.max(1,back/4);
        // Include nearer peaks on either side without joining them over
        // an unobserved valley. Keep the shared packet cap and don't
        // wait for a nearer peak before feeding another eligible row.
        if(compact)front=Math.max(front,Math.min(24,2+(int)Math.ceil((center-ridge[0])/32)));
        for(int row=-front;row<=back;row++){
            double d=center+32*row;
            if(d>radius||d<768||compact&&!sampledRow(ridge,count,d))continue;
            double half=1.04*d/(length*aim.px());
            int n=Math.max(12,Math.min(80,(int)Math.ceil(half/6)));
            for(int j=0;j<=n;j++){
                // Alternate sides. Cutting off a row can never create
                // a rectangular high-resolution box in the middle.
                int i=(j&1)==0?j/2:n-j/2;
                double offset=half*(2d*i/n-1);
                int x=(int)Math.floor(aim.x()+d*fx+offset*aim.rx());
                int z=(int)Math.floor(aim.z()+d*fz+offset*aim.rz());
                if(!LodWorldBounds.insideChunk(x>>4,z>>4)||LodWorldBounds.needsClipping(x&-32,z&-32,32))continue;
                long key=tileKey(1,x>>5,z>>5);
                if(!admitted.contains(key)&&inBelt.add(key)){
                    if(beltSize==belt.length){inBelt.remove(key);return;}
                    belt[beltSize++]=key;
                }
                contacts.add(tileKey(0,x>>4,z>>4));
            }
        }
    }

    private LodHorizonFocus.Plan stepBelt(LodStore store,long now,long deadline){
        int limit=Math.min(beltSize,beltRead<48?48:beltSize),ops=0;
        while(beltRead<limit){
            admit(store,belt[beltRead++],RAW,now);
            if((++ops>=24||System.nanoTime()>=deadline)&&beltRead<limit)return null;
        }
        return snapshot();
    }

    LodHorizonFocus.Plan step(LodStore store,LodLongSet drawn,double radius,long now,long deadline){
        if(!due(System.nanoTime()))return null;
        if(overviewReview&&stage==2){
            overviewReview=false;
            if(System.nanoTime()-since<FIRST_ARRIVALS)proposeBelt(store,radius,now);
        }
        // The first raw contact packet can depart immediately. Never
        // publish a mutable transect to generation workers mid-slice.
        if(beltRead<beltSize&&beltRead<48)return stepBelt(store,now,deadline);
        if(sweep!=null){
            fan=sweep.step(deadline);
            if(fan==null)return null;
            sweep=null;
        }
        if(beltRead<beltSize)return stepBelt(store,now,deadline);
        int rays=stage==0?13:stage<3?43:stage<5?65:97;
        if(ray<rays){
            int count=0;
            do{
                // The full [-1,1] frustum plus a guard beyond BOTH edges.
                // Permute strips so every sector is visited early.
                double u=2.14*((ray*37%rays)/(double)(rays-1)-.5);
                trace(store,drawn,radius,u);
                ray++;
            }while(ray<rays&&++count<16&&System.nanoTime()<deadline);
            return null;
        }
        // The original first ridge is a separate lane. Revisit exact
        // survey data only when later ordinary support slots are due.
        while(fan!=null&&stage>=3&&probeRay<LodReliefFan.RAYS){
            fan.review(probeRay++,aim,store,this,point);
            if(System.nanoTime()>=deadline)return null;
        }
        while(sort<sectors.size()){
            sectors.get(sort++).sort(ORDER);
            if(System.nanoTime()>=deadline)return null;
        }
        // Admit round-robin, not an entire preferred sector in one pass.
        int ops=0;
        int limit=reviewedLimit(stage,beltSize,witnessed.size());
        do{
            while(turn<3*SECTORS){
                int i=turn++,lane=i/SECTORS;
                if(lane==RAW?groups>=limit:lane==SCOUT?survey.size()>=SUPPORT[stage]:outer.size()>=DISTANT[stage])continue;
                var choices=sectors.get(i);
                if(cursor[i]>=choices.size())continue;
                Patch p=choices.get(cursor[i]++);
                if(p.sampledRise>0)++measuredSupports;
                if((stage==0||overviewReview&&stage==1)&&p.lane==RAW)firstSectors|=1<<p.sector;
                admit(store,p.key,p.lane,now);
                if(++ops>=64||System.nanoTime()>=deadline)return null;
            }
            for(int i=0;i<turn;i++){
                int lane=i/SECTORS;
                boolean room=lane==RAW?groups<limit:lane==SCOUT?survey.size()<SUPPORT[stage]:outer.size()<DISTANT[stage];
                if(room&&cursor[i]<sectors.get(i).size()){turn=0;break;}
            }
        }while(turn==0);
        if(stage==0)proposeBelt(store,radius,now);
        stage++;advance();
        return snapshot();
    }

    // A late but measured rise needn't sit behind every blind footprint
    // from the first overview. Preserve the first full support round and
    // the relative cross-screen order of both lists. Keep one speculative
    // slot in four available even when every measured support is blocked.
    static List<LodTile> interleave(List<LodTile> order,LodLongSet measured){
        if(measured.isEmpty()||order.size()<=20)return order;
        List<LodTile> result=new ArrayList<>(order.size());
        result.addAll(order.subList(0,20));
        int front=20,other=20;
        while(front<order.size()||other<order.size()){
            for(int n=0;n<3&&front<order.size();){
                LodTile t=order.get(front++);
                if(measured.contains(t.key)){result.add(t);n++;}
            }
            while(other<order.size()){
                LodTile t=order.get(other++);
                if(!measured.contains(t.key)){result.add(t);break;}
            }
        }
        return result;
    }

    private LodHorizonFocus.Plan snapshot(){
        // Zip lanes so a contacting ridge can reach L0 while the next
        // support ring and distant silhouettes are both still in flight.
        List<LodTile> work=new ArrayList<>(near.size()+survey.size()+outer.size());
        List<LodTile> support=interleave(survey,observed);
        int a=0,b=0,c=0;
        while(a<near.size()||b<survey.size()||c<outer.size()){
            for(int j=0;j<16&&a<near.size();a++){
                LodTile t=near.get(a);
                if(t.level==1||contacts.contains(t.key)){work.add(t);j++;}
            }
            for(int j=0;j<5&&b<support.size();j++)work.add(support.get(b++));
            for(int j=0;j<3&&c<outer.size();j++)work.add(outer.get(c++));
        }
        // Keep every raw neighbor in the demand (and generationLevel),
        // but let actual sampled first contacts and group supports reach
        // the mesh workers before guards that may never face the camera.
        for(LodTile t:near)if(t.level==0&&!contacts.contains(t.key))work.add(t);
        return work.isEmpty()?null:new LodHorizonFocus.Plan(work,contacts,
                beltSize==0?0:since+FIRST_ARRIVALS,near,fan,pressingCold);
    }

    private void admit(LodStore store,long key,int lane,long now){
        if(!admitted.add(key))return;
        int l=keyLevel(key),x=keyX(key),z=keyZ(key);
        LodTile t=store.getOrCreate(l,x,z,now);
        if(l!=1){(lane==SCOUT?survey:outer).add(t);return;}
        // Every raw L1 already needs all four columns. Request their real
        // L0 meshes directly and retain the exact common support as well.
        near.add(t);groups++;
        for(int j=0;j<4;j++){
            int cx=(x<<1)+(j&1),cz=(z<<1)+(j>>1);
            admitted.add(tileKey(0,cx,cz));
            near.add(store.getOrCreate(0,cx,cz,now));
        }
    }

    void witness(int sector,int cx,int cz,double d,double gain){
        observed.add(tileKey(3,cx>>3,cz>>3));
        offer(SCOUT,sector,3,cx,cz,d,gain);
        Patch p=proposals.get(tileKey(3,cx>>3,cz>>3));
        if(p!=null)p.sampledRise+=gain;
    }

    private void offer(int lane,int sector,int level,int cx,int cz,double d,double gain){
        int x=cx>>level,z=cz>>level;
        long key=tileKey(level,x,z);
        if(admitted.contains(key))return;
        Patch p=proposals.get(key);
        if(p==null){
            int size=tileSizeBlocks(level);
            if(LodWorldBounds.needsClipping(x*size,z*size,size))return;
            p=new Patch(key,sector,lane,d);
            proposals.put(key,p);sectors.get(lane*SECTORS+sector).add(p);
        }
        p.range=Math.min(p.range,d);p.gain+=gain;
    }

    private void trace(LodStore store,LodLongSet drawn,double radius,double u){
        LodHorizonFocus.Aim a=aim;
        int sector=Math.max(0,Math.min(SECTORS-1,(int)((u+1)*.5*SECTORS)));
        float eye=WorldCurvature.radiusAtEye(a.y()),surface=WorldCurvature.surfaceRadius(eye,a.y());
        double ux=a.ry()*a.fz()-a.rz()*a.fy(),uy=a.rz()*a.fx()-a.rx()*a.fz(),uz=a.rx()*a.fy()-a.ry()*a.fx();
        if(uy<0){ux=-ux;uy=-uy;uz=-uz;}
        double sx=a.fx()+a.rx()*u/a.px(),sz=a.fz()+a.rz()*u/a.px();
        double top=-1.04;
        double scoutRadius=Math.min(14_000,Math.max(6800,a.focal()*.86));
        double end=Math.min(radius,stage==0?49152:stage<3?131072:196608);
        int lastX=Integer.MIN_VALUE,lastZ=0,level=0;
        long key=0;
        for(double d=320;d<end;){
            int x=(int)Math.floor(a.x()+d*sx),z=(int)Math.floor(a.z()+d*sz),cx=x>>4,cz=z>>4;
            if(!LodWorldBounds.insideChunk(cx,cz))break;
            if(lastX!=cx||lastZ!=cz){
                lastX=cx;lastZ=cz;
                for(level=0;level<=store.maxLevel;level++){
                    key=tileKey(level,cx>>level,cz>>level);
                    if(drawn.contains(key))break;
                    if(admitted.contains(key)){
                        LodTile proposed=store.tiles.get(key);
                        if(proposed!=null&&proposed.isCompleteFor())break;
                    }
                }
            }
            double baseStep=stage==0?(d<7200?12:Math.max(32,d/128)):stage>1&&d<Math.min(scoutRadius,10000)
                    ?Math.max(8,d/700):d<6800?Math.max(8,d/500):Math.max(24,d/140);
            double cellStep=level<=store.maxLevel?Math.min(d*0.035,Math.max(4,(1<<level)*0.5)):baseStep;
            double step=Math.max(baseStep,cellStep);
            if(level>store.maxLevel){d+=step;continue;}
            double h=store.heightAt(level,x>>level,z>>level);
            if(h<0){d+=step;continue;}
            WorldCurvature.curveRelative(point,d*sx,h-a.y(),d*sz,eye,surface);
            double depth=a.fx()*point.x+a.fy()*point.y+a.fz()*point.z;
            if(depth<=0){d+=step;continue;}
            double v=(ux*point.x+uy*point.y+uz*point.z)*a.py()/depth;
            double rise=Math.max(0,Math.min(1.04,v)-top);
            if(beltSize>0&&level==0&&rise>0){
                long group=tileKey(1,cx>>1,cz>>1);
                if(inBelt.contains(group))witnessed.add(group);
            }
            top=Math.max(top,Math.min(1.04,v));
            double range=Math.sqrt(d*d*(sx*sx+sz*sz)+(h-a.y())*(h-a.y()));
            // A projected first hit on a coarse step can request a small
            // true raw patch immediately, alongside the wider scout. Never
            // upsample the step, or use it as proof of depth/visibility.
            boolean early=stage<=1&&range<Math.min(6800,.80*a.focal());
            if((level>0||range>768)&&(level<=3||early)&&rise>0&&range<Math.min(12000,1.25*a.focal())){
                // Only the first crossing in each angular sector counts.
                // A level ocean suggests an entire false ridge at once.
                // Keep the ordinary full survey in that case. This never
                // declares open water, or obstructs later island work.
                if((stage==0||overviewReview&&stage==1)&&(testedSectors&(1<<sector))==0){
                    testedSectors|=1<<sector;
                    LodTile tile=store.tiles.get(key);
                    int cell=((x>>level)&15)+16*((z>>level)&15);
                    if(tile!=null&&(tile.flags[cell]&LodTile.KNOWN)!=0){
                        if(!LodColors.isWaterState(tile.topState[cell]&65535))landSectors|=1<<sector;
                        else if(stage==0)waterVote(sector,h);
                    }
                }
                offer(RAW,sector,1,cx,cz,range,rise);
                contacts.add(tileKey(0,cx,cz));
            }
            if(level<=3||v>1.15){d+=step;continue;}
            double error=Math.min(.20,15*a.py()/d);
            if(v< -1.04-error||rise==0&&v<top-error){d+=step;continue;}
            if(range<scoutRadius){
                offer(SCOUT,sector,3,cx,cz,range,rise);
            }else if(rise>0){
                int l=Math.max(4,Math.getExponent(Math.max(1,d*20/a.focal())));
                if(l<level)offer(OUTER,sector,l,cx,cz,range,rise);
            }
            d+=step;
        }
    }
}

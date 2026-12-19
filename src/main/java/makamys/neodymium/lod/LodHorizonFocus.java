package makamys.neodymium.lod;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import makamys.neodymium.renderer.WorldCurvature;

import static makamys.neodymium.lod.LodMath.*;

/**
 * Client-thread predictor. Never used to cull, synthesize terrain, or mark a
 * zoom tier complete. Only requests children of the last published surface;
 * the ordinary masked parent remains responsible for all other quadrants.
 */
final class LodHorizonFocus {
    static final int LIMIT=224, RAYS=33;
    private static final long DWELL_NANOS=110_000_000L;

    /** Projection at the selected lens, not the in-flight animation. */
    record Aim(double x,double y,double z,double fx,double fy,double fz,
               double rx,double ry,double rz,double px,double py,double focal,double zoom){
        boolean matches(Aim b){
            if(b==null || zoom!=b.zoom || Math.abs(x-b.x)>3 || Math.abs(z-b.z)>3 || Math.abs(y-b.y)>2
                    || Math.abs(px-b.px)>.05*px || Math.abs(py-b.py)>.05*py)return false;
            // Compare to the original aim, so slow movement eventually retargets.
            double tol=.10/Math.max(px,py);
            return square(fx-b.fx)+square(fy-b.fy)+square(fz-b.fz)<=tol*tol
                    && square(rx-b.rx)+square(ry-b.ry)+square(rz-b.rz)<.01;
        }
        private static double square(double value){return value*value;}
    }

    /** Two recently aimed directions at this eye. Keep only addresses of
     * ancestor branches, not terrain, readiness flags, meshes or draw masks.
     * The ordinary traversal must revalidate and cover each quadrant again. */
    static final class Returns {
        private static final int MAX_KEYS=8192;
        private static final long LIFE=60_000_000_000L;
        private record Entry(Aim aim,long time,LodLongSet branches){}
        private Entry newest,prior;

        void clear(){newest=prior=null;}
        void remember(Aim aim,List<LodTile> visible,long now){
            if(aim==null || visible.isEmpty() || visible.size()>MAX_KEYS)return;
            LodLongSet branches=new LodLongSet(visible.size());
            for(LodTile t:visible){
                for(int l=t.level+1;l<=MAX_LEVEL;l++){
                    int shift=l-t.level;
                    if(!branches.add(tileKey(l,t.tx>>shift,t.tz>>shift)))break;
                    if(branches.size()>=MAX_KEYS)return;
                }
            }
            if(newest==null||!newest.aim.matches(aim))prior=newest;
            newest=new Entry(aim,now,branches);
        }
        LodLongSet lookup(Aim next,long now){
            if(newest!=null&&now-newest.time<LIFE&&newest.aim.matches(next))return newest.branches;
            if(prior!=null&&now-prior.time<LIFE&&prior.aim.matches(next))return prior.branches;
            return null;
        }
    }

    /** Worker threads read only this fully assembled, never-mutated demand. */
    static final class Plan {
        final LodLongSet keys=new LodLongSet();
        final List<LodTile> work;
        // The highest-gain L0 tiles may be stale before ever contributing
        // if a neighboring raw column finishes between build and publish.
        static final int FRONT_LIMIT=64;
        final List<LodTile> front;
        // Projected one-block source proposals, including the narrow
        // first-contact uncertainty band. Exclude group-only guards.
        // Used solely for ordering, never for coverage or admission proofs.
        final List<LodTile> contacts;
        // Preserve the four raw sources of a selected L1 as one local
        // packet on instant dry ridges. Guards complete the real seam but
        // cannot usurp a projected contact's slot in the mesh mailbox.
        final List<LodTile> firstReads;
        private final LodLongSet rush;
        private final long rushUntil;
        final LodReliefFan fan;

        boolean bridgeSource(int cx,int cz,long now){
            return rush!=null&&now-rushUntil<0&&rush.contains(tileKey(3,cx>>3,cz>>3));
        }

        boolean firstSource(int cx,int cz,long now){
            return rush!=null&&now-rushUntil<0&&rush.contains(tileKey(0,cx,cz));
        }
        final int minLevel,maxLevel;
        final long sourceSlots;
        Plan(List<LodTile> input){this(input,null);}
        Plan(List<LodTile> input,LodLongSet firstHits){this(input,firstHits,0);}
        Plan(List<LodTile> input,LodLongSet firstHits,long until){this(input,firstHits,until,null);}
        Plan(List<LodTile> input,LodLongSet firstHits,long until,List<LodTile> packets){
            this(input,firstHits,until,packets,null);
        }
        Plan(List<LodTile> input,LodLongSet firstHits,long until,List<LodTile> packets,LodReliefFan survey){
            this(input,firstHits,until,packets,survey,false);
        }
        Plan(List<LodTile> input,LodLongSet firstHits,long until,List<LodTile> packets,
             LodReliefFan survey,boolean fromPress){
            fan=survey;
            rushUntil=until;
            rush=until==0?null:new LodLongSet();
            work=List.copyOf(input);
            int low=MAX_LEVEL,high=0;
            int banks=0;
            long slots=0;
            List<LodTile> priority=new ArrayList<>(FRONT_LIMIT);
            List<LodTile> surface=firstHits==null?null:new ArrayList<>();
            for(LodTile t:work){
                if(!keys.add(t.key))throw new IllegalArgumentException("Duplicate focus demand");
                if(fromPress&&rush!=null&&t.level==3&&banks++<20)rush.add(t.key);
                low=Math.min(low,t.level);high=Math.max(high,t.level);
                slots+=1L<<(Math.min(4,t.level)*2);
                if(t.level==0&&priority.size()<FRONT_LIMIT)priority.add(t);
                if(surface!=null&&t.level==0&&firstHits.contains(t.key)){
                    surface.add(t);
                    if(rush!=null)rush.add(t.key);
                }
            }
            minLevel=low;maxLevel=high;sourceSlots=slots;
            front=List.copyOf(priority);
            contacts=surface==null?List.of():List.copyOf(surface);
            if(rush!=null&&packets!=null){
                List<LodTile> ready=new ArrayList<>();
                for(LodTile t:packets)if(t.level==0&&keys.contains(t.key)){
                    ready.add(t);rush.add(t.key);
                }
                firstReads=List.copyOf(ready);
            }else firstReads=contacts;
        }
        int finer(int cx,int cz,int ordinary){
            // The survey can request one precise L3 input only. It never
            // touches the selection keys or overwrites finer demand.
            if(fan!=null&&(ordinary<0||ordinary>3)&&fan.needs(cx,cz))ordinary=3;
            for(int l=minLevel;l<=maxLevel&&(ordinary<0||l<ordinary);++l)
                if(keys.contains(tileKey(l,cx>>l,cz>>l)))return l;
            return ordinary;
        }
    }

    // Keep the hot ray loops allocation-free except for candidates that may
    // enter the ranking. A miss here only changes order, never visibility.
    private static final class Pick {
        final long key;
        double score;
        Pick bridge;
        boolean direct, admitted;
        Pick(long key){this.key=key;}
    }
    private final Map<Long,Pick> picks=new HashMap<>();
    private final List<LodTile> prepared=new ArrayList<>(LIMIT);
    private Aim aim;
    private long since;
    private int ray,cursor;
    private List<Pick> ordered;
    private boolean finished;
    private int rawSlots;
    static final int MAX_RAW_SLOTS=192;
    static final int EXTRA=128,EXTRA_SLOTS=640;
    private Plan previous;
    private boolean reviewed;
    // One bounded second pass goes all the way to L0 on front-facing
    // terrain. An L1 request already needs the same four raw columns. L2
    // may have been reduced before arrival; never infer L0 from those cells.
    static final int SINGLES=288;
    private final Map<Long,Pick> singles=new HashMap<>();
    private List<Pick> nearest;
    private int singleCursor,chosen;
    private void clearSingles(){
        singles.clear();nearest=null;singleCursor=chosen=0;
    }
    // Revisiting once after the first bridges have started drawing reveals
    // nearer crests that the original coarse heightfield could not locate.
    void review(long now,Plan published){
        if(aim==null||aim.zoom<16||!finished||reviewed||published==null||now-since<750_000_000L)return;
        int bridges=0;
        for(LodTile t:published.work){
            if(t.level>=1&&t.level<=4&&t.isCompleteFor()&&++bridges>=14)break;
        }
        // Slow/background clients must not consume the only recheck on
        // an untouched overview. Wait for real source grids.
        if(bridges<14&&now-since<1_650_000_000L)return;
        if(bridges==0){reviewed=true;return;}
        reviewed=true;previous=published;ray=cursor=rawSlots=0;finished=false;
    }

    boolean update(Aim next,long now){
        if(next==null && aim==null || aim!=null && aim.matches(next))return false;
        previous=null;reviewed=false;
        clearSingles();
        aim=next;since=now;ray=cursor=0;finished=false;rawSlots=0;ordered=null;picks.clear();prepared.clear();
        return true;
    }
    boolean pending(){return aim!=null&&!finished;}
    boolean due(long now,boolean pressed){return pending()&&(pressed||now-since>=DWELL_NANOS);}

    // A single coarse support can hide the neighboring crest exactly at
    // an eight-chunk boundary. Look one raw patch across those seams only
    // for the largest front-most gains, staying inside both existing caps.
    // A neighbor is a request, never occlusion or tier-readiness evidence.
    private void bridgeSeams(LodLongSet drawn,double radius){
        int count=0;
        for(int i=0;i<Math.min(48,nearest.size())&&count<12;++i){
            Pick crest=nearest.get(i);
            int cx=keyX(crest.key),cz=keyZ(crest.key);
            for(int axis=0;axis<2&&count<12;++axis){
                int edge=(axis==0?cx:cz)&7;
                if(edge!=0&&edge!=7)continue;
                int delta=edge==0?-1:1;
                int x=cx+(axis==0?delta:0),z=cz+(axis==1?delta:0);
                if(!LodWorldBounds.insideChunk(x,z))continue;
                double dx=x*16d+8-aim.x,dz=z*16d+8-aim.z;
                double depth=dx*aim.fx+dz*aim.fz;
                if(depth<384||depth>Math.min(radius,12000)
                        ||Math.abs(dx*aim.rx+dz*aim.rz)>depth/aim.px+12)continue;
                long support=tileKey(3,x>>3,z>>3);
                if(!drawn.contains(support)&&!previous.keys.contains(support))continue;
                long patch=tileKey(1,x>>1,z>>1);
                if(previous.keys.contains(patch)||picks.containsKey(patch))continue;
                Pick bridge=new Pick(patch);
                bridge.direct=true;bridge.score=crest.score*.35;
                picks.put(patch,bridge);++count;
                for(int b=0;b<4;b++){
                    int nx=(x&~1)+(b&1),nz=(z&~1)+(b>>1);
                    if(!LodWorldBounds.insideChunk(nx,nz))continue;
                    long k=tileKey(0,nx,nz);
                    if(singles.containsKey(k))continue;
                    Pick cell=new Pick(k);
                    cell.bridge=bridge;cell.score=crest.score*.35;
                    singles.put(k,cell);
                }
            }
        }
        if(count!=0){
            nearest=new ArrayList<>(singles.values());
            nearest.sort(Comparator.comparingDouble((Pick p)->-p.score).thenComparingLong(p->p.key));
        }
    }

    /** Integrate a few independent angular strips per frame, then materialize
     * only the best keys. Never scan the world or block on a GPU readback. */
    Plan step(LodStore store,LodLongSet drawn,double radius,long nowMs,long deadline){
        if(!pending())return null;
        // The first proposal stays compact, to start work before the lens
        // arrives. Once bridges exist, continue the original ray sequence
        // through both shoulders of the projected frustum.
        int rays=previous==null?RAYS:49;
        if(ray<rays){
            int count=0;
            do{
                int stripe=(ray+1)/2*(ray%2==0?-1:1);
                trace(aim,.64*stripe/(RAYS/2),store,drawn,radius);
                ++ray;
            }while(ray<rays && ++count<7 && System.nanoTime()<deadline);
            return null;
        }
        if(ordered==null){
            if(previous!=null){
                nearest=new ArrayList<>(singles.values());
                nearest.sort(Comparator.comparingDouble((Pick p)->-p.score).thenComparingLong(p->p.key));
                bridgeSeams(drawn,radius);
            }
            ordered=new ArrayList<>(picks.values());
            ordered.sort(Comparator.comparingDouble((Pick p)->-p.score).thenComparingLong(p->p.key));
            return null;
        }
        int count=0;
        while(cursor<ordered.size()&&prepared.size()<(previous==null?LIMIT:EXTRA)){
            Pick pick=ordered.get(cursor++);
            // Extra depth is useful only behind an admitted bridge. Each step
            // keeps the existing 4x4 mask's whole-grandchild guarantee.
            if(!pick.direct&&(pick.bridge==null||!pick.bridge.admitted))continue;
            // L1/L2 need the full raw/native path here, not sparse samples.
            // Limit source columns as well as tiles, inside the existing cap.
            int l=keyLevel(pick.key);
            if(l<3){
                int slots=1<<(2*l);
                if(rawSlots+slots>(previous==null?MAX_RAW_SLOTS:EXTRA_SLOTS))continue;
                rawSlots+=slots;
            }
            pick.admitted=true;
            long k=pick.key;
            LodTile t=store.getOrCreate(keyLevel(k),keyX(k),keyZ(k),nowMs);
            prepared.add(t);
            if(++count>=48 || System.nanoTime()>=deadline)return null;
        }
        if(previous!=null){
            while(singleCursor<nearest.size()&&chosen<SINGLES){
                Pick pick=nearest.get(singleCursor++);
                if(!pick.direct&&(pick.bridge==null||!pick.bridge.admitted))continue;
                prepared.add(store.getOrCreate(0,keyX(pick.key),keyZ(pick.key),nowMs));
                ++chosen;
                if(++count>=32||System.nanoTime()>=deadline)return null;
            }
            clearSingles();
        }
        finished=true;
        if(previous!=null){
            if(prepared.isEmpty()){previous=null;ordered=null;picks.clear();return null;}
            // The completed prefix covers the largest projected area. Keep
            // all prior demands and their parent-before-child order.
            int keep=Math.min(32,previous.work.size());
            prepared.addAll(0,previous.work.subList(0,keep));
            prepared.addAll(previous.work.subList(keep,previous.work.size()));
            previous=null;
        }
        Plan result=new Plan(prepared);
        ordered=null;picks.clear();prepared.clear();
        return result;
    }

    private void trace(Aim a,double u,LodStore store,LodLongSet drawn,double radius){
        float eye=WorldCurvature.radiusAtEye(a.y),surface=WorldCurvature.surfaceRadius(eye,a.y);
        WorldCurvature.Position point=new WorldCurvature.Position();
        // Build the orthogonal up vector from forward and screen right.
        double ux=a.ry*a.fz-a.rz*a.fy,uy=a.rz*a.fx-a.rx*a.fz,uz=a.rx*a.fy-a.ry*a.fx;
        if(uy<0){ux=-ux;uy=-uy;uz=-uz;}
        double sx=a.fx+a.rx*u/a.px,sz=a.fz+a.rz*u/a.px;
        // Score the central half first. Guard rays on each side keep a
        // feathered shoulder instead of cutting off work at the crop boundary.
        boolean revisit=previous!=null;
        double lo=revisit?-1:-.5,weight=Math.abs(u)>.501?(revisit?.33:.12):1;
        boolean previousWater=false;
        // Sample at the overview cell scale. The horizon estimate only ranks
        // likely crest/contact cells. Behind-ridge terrain is not discarded.
        double upper=revisit?1:.5;
        double end=Math.min(radius,revisit?Math.min(20000,a.focal):262144);
        for(double d=384;d<end;d+=revisit?Math.max(4,d/1536):Math.max(8,d/96)){
            int cx=(int)Math.floor((a.x+d*sx)/16),cz=(int)Math.floor((a.z+d*sz)/16);
            if(!LodWorldBounds.insideChunk(cx,cz))break;
            int level=0;
            long source=0;
            while(level<=store.maxLevel){
                source=tileKey(level,cx>>level,cz>>level);
                if(drawn.contains(source))break;
                if(revisit&&level>=1&&level<=4&&previous.keys.contains(source)){
                    LodTile tile=store.tiles.get(source);
                    if(tile!=null&&tile.isCompleteFor())break;
                }
                ++level;
            }
            if(level>store.maxLevel)continue;
            int bx=(int)Math.floor(a.x+d*sx),bz=(int)Math.floor(a.z+d*sz);
            double h=store.heightAt(level,bx>>level,bz>>level);
            boolean known=h>=0;
            if(!known)h=64;
            WorldCurvature.curveRelative(point,d*sx,h-a.y,d*sz,eye,surface);
            double depth=a.fx*point.x+a.fy*point.y+a.fz*point.z;
            if(depth<=0)continue;
            double v=(ux*point.x+uy*point.y+uz*point.z)*a.py/depth;
            double edge=Math.min(upper,v),gain=Math.max(0,edge-lo);
            if(known)lo=Math.max(lo,edge);
            if(revisit){
                // Only propose descendants of a drawn surface or a
                // complete planned bridge. Neither is proof of visibility.
                if(!known||level<1||level>4||gain<=0||d>a.focal)continue;
                // Retain the original weighting within the center, but use
                // spare raw capacity outside that small box too. Include any
                // crest rising through the boundary, not just its last point.
                double core=Math.max(0,Math.min(.5,edge)-Math.max(-.5,edge-gain));
                gain=core+.28*(gain-core);
                // Compare first-surface gain across the whole projected
                // center, not a screen row. Range rather than camera pitch
                // gives a nearby ridge priority even above the crosshair.
                double range=Math.hypot(d*Math.hypot(sx,sz),h-a.y);
                double proximity=Math.max(.25,Math.min(4,5500/Math.max(1,range)));
                double value=weight*gain*proximity;
                Pick bridge=null;
                if(level>2){
                    int fine=level-2;
                    long key=tileKey(fine,cx>>fine,cz>>fine);
                    if(!previous.keys.contains(key)){
                        bridge=picks.computeIfAbsent(key,Pick::new);
                        bridge.direct=true;
                        bridge.score+=value*(fine==1?1:.65);
                    }
                }
                // A complete active/drawn L1 or L2, or an admitted raw
                // bridge, is required to replace a full masked quadrant.
                if(range<=Math.min(12000,a.focal)){
                    Pick cell=singles.computeIfAbsent(tileKey(0,cx,cz),Pick::new);
                    if(bridge==null)cell.direct=true;else cell.bridge=bridge;
                    cell.score+=value*proximity;
                }
                continue;
            }
            // Sea-level samples over a long span add up to a tempting
            // but low-information score. Favor an observed landfall or a
            // broken shoreline. Never treat sampled water as proof of an
            // empty area: even a completely blue overview can hide islands.
            double coast=1;
            if(a.zoom>=32&&known){
                LodTile t=store.tiles.get(source);
                int cell=((bz>>level)&15)*16+((bx>>level)&15);
                if(t!=null&&(t.flags[cell]&LodTile.CENTER)!=0){
                    boolean water=t.waterCells>0&&LodColors.isWaterState(t.topState[cell]&65535);
                    if(water)coast=t.waterCells==CELL_COUNT?.25:.45;
                    else if(previousWater&&gain>0)coast=2.2;
                    previousWater=water;
                }else previousWater=false;
            }
            boolean nearCrest=(a.zoom>=32||a.zoom>=16&&known)&&gain>0&&d<Math.min(11000,a.focal*.72);
            if(level<1 || level<=3 && !nearCrest || v<-.85 || v>.95 || gain<=0 && v<lo-.075)continue;
            // A 4x4 fallback mask can cover independent grandchildren. Never
            // bypass that bridge, even for a 64x lens or an extreme pan.
            int desired=Math.max(3,Math.getExponent(Math.max(1,d*2.5/a.focal)));
            int child=Math.max(level-2,desired);
            if(child>=level && level>3)continue;
            long key=tileKey(child,cx>>child,cz>>child);
            // Favor real positive silhouette gain over repeated flat cells.
            // A bounded foreground bonus breaks ties without dropping the horizon.
            double near=Math.min(2,Math.max(.3,8000/d));
            double benefit=weight*(gain+(known?.0005:.000125))*Math.sqrt(near);
            // L3 uses 64 source columns; higher levels need 256.
            benefit*=child==3?2:1;
            // At high magnification a second layer behind the bridge can
            // resolve the wooded middle distance while the farthest cells
            // still occupy only a narrow band. Taper, never clip, that band.
            if(a.zoom>=32)benefit*=coast*Math.max(.36,Math.min(1,a.focal/d));
            Pick base=null;
            if(child<level){
                base=picks.computeIfAbsent(key,Pick::new);
                base.direct=true;
                base.score+=benefit;
            }
            // At a high lens a two-level promotion can still leave 32-64
            // block cells over the center. Compete for the SAME bounded
            // budget with a second, smaller patch behind the bridge.
            int detail=Math.max(desired,child-2);
            Pick parent=base;
            if(a.zoom>=32 && detail<child){
                Pick inner=picks.computeIfAbsent(tileKey(detail,cx>>detail,cz>>detail),Pick::new);
                inner.bridge=base;
                // An 8-block child needs only 64 columns; its completed
                // bridge already contains some of those. Weight a strong
                // descendant almost alongside the parent, not behind all
                // of the low-gain flat horizon. Keep the admission guard.
                inner.score+=benefit*(detail==3?.97:detail==4?.78:.5);
                parent=inner;
            }
            // On the near, high-gain crest L3 cells can span dozens of
            // pixels. Spend a bounded part of the plan on true fine samples
            // behind a bridge (or over a previously published L2/L3).
            if(nearCrest && detail<=4){
                int fine=Math.max(1,Math.min(detail,level)-2);
                Pick nearPick=picks.computeIfAbsent(tileKey(fine,cx>>fine,cz>>fine),Pick::new);
                if(parent!=null)nearPick.bridge=parent;else nearPick.direct=true;
                nearPick.score+=benefit*.28;
            }
        }
    }
}

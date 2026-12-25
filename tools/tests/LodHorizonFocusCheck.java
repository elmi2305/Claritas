package makamys.neodymium.lod;

import java.nio.FloatBuffer;
import makamys.neodymium.config.Config;
import static makamys.neodymium.lod.LodMath.*;

/** Headless regression of the policy, not an image or gameplay performance test. */
public final class LodHorizonFocusCheck {
    private static void check(boolean test,String why){if(!test)throw new AssertionError(why);}

    private static LodView frame(double yaw,double zoom){
        yaw=Math.toRadians(yaw);
        double fx=-Math.sin(yaw),fz=Math.cos(yaw),p=Math.toRadians(.25);
        FloatBuffer m=FloatBuffer.allocate(16),projection=FloatBuffer.allocate(16);
        m.put(0,(float)-fz);m.put(8,(float)fx);
        m.put(1,(float)(fx*Math.sin(p)));m.put(5,(float)Math.cos(p));m.put(9,(float)(fz*Math.sin(p)));
        m.put(2,(float)(-fx*Math.cos(p)));m.put(6,(float)Math.sin(p));m.put(10,(float)(-fz*Math.cos(p)));
        projection.put(0,(float)(.3182472*zoom));projection.put(5,(float)(.5657728*zoom));
        LodView v=new LodView();v.update(m,projection,1920,1080,zoom);return v;
    }

    private static String[] getLoadingNames(){
        try{
            var f=GuiLodSettings.class.getDeclaredField("LOADING_NAMES");
            f.setAccessible(true);return (String[])f.get(null);
        }catch(ReflectiveOperationException e){throw new AssertionError(e);}
    }

    private static void nearRidge(double yaw,int lens){
        if(lens==64)reliefFan(yaw);
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        store.maxLevel=4;
        LodLongSet drawn=new LodLongSet();
        // The lower-resolution source is already present, but there is
        // no pre-existing L0, nor a far horizon to force a review.
        for(int tx=-6;tx<=6;tx++)for(int tz=-96;tz<=96;tz++){
            LodTile t=store.getOrCreate(3,tx,tz,0);
            java.util.Arrays.fill(t.height,(short)(Math.abs(tz)==38?112:72));
            java.util.Arrays.fill(t.flags,(byte)(LodTile.KNOWN|LodTile.CENTER));
            t.known=t.exact=256;drawn.add(t.key);
        }
        check(LodSurfaceSurvey.waves()&&LodSurfaceSurvey.patches(),"Zoom priority should use full-width surfaces outside benchmarks");
        LodAimWaves waves=new LodAimWaves();
        LodHorizonFocus.Aim a=frame(yaw,1).aim(0.5,175.1,0.5,lens);
        long firstPress=System.nanoTime()-500_000_000L;
        waves.reset(a,firstPress);
        waves.begin(true);
        check(waves.pressingCold(),"incoming press lost first contact");
        LodHorizonFocus.Plan wave=null;
        // Even with a far visibility radius the front is admitted first:
        // at most 13 rays, two 7-ray slices and a bounded admission slice.
        for(int i=0;i<4&&wave==null;i++)wave=waves.step(store,drawn,131072,0,Long.MAX_VALUE);
        check(wave!=null&&!wave.front.isEmpty(),"no raw wave");
        check(!wave.contacts.isEmpty(),"missing first-contact lane");
        int position=-1;
        for(LodTile tile:wave.contacts){
            check(tile.level==0&&wave.work.indexOf(tile)>position,"non-raw or unordered first-contact address");
            position=wave.work.indexOf(tile);
        }
        check(wave.contacts.size()<wave.work.size(),"support leaked to first-contact lane");
        LodContactStream stream=new LodContactStream();
        stream.reset(wave);
        check(!stream.pending(),"incomplete raw source became a mesh");
        LodTile firstHit=wave.contacts.get(0),lastHit=wave.contacts.get(wave.contacts.size()-1);
        check(firstHit!=lastHit,"test ridge has only one first hit");
        stream.offer(lastHit.key);stream.offer(firstHit.key);stream.offer(firstHit.key);
        for(LodTile tile:wave.work)if(!wave.contacts.contains(tile))stream.offer(tile.key);
        check(stream.poll()==firstHit&&stream.poll()==lastHit&&stream.poll()==null,"source arrival reordered or leaked guards");
        firstHit.exact=256;
        stream.reset(wave);
        check(stream.poll()==firstHit&&!stream.pending(),"existing source ignored on first plan");
        firstHit.gpuFirstVertex=0;firstHit.meshGood=firstHit.meshComplete=true;
        firstHit.meshedSourceVersion=firstHit.dataVersion;
        firstHit.meshedVersion=firstHit.meshInputVersion-1;
        check(stream.join(1000)==firstHit,"lost join changed before first publication");
        firstHit.meshPending=true;
        check(stream.join(1000)==null,"duplicate pending repair");
        firstHit.meshPending=false;firstHit.meshedSourceVersion--;
        check(stream.join(1000)==null,"treated source edit as rim repair");
        firstHit.meshedVersion=firstHit.meshedSourceVersion=-1;
        firstHit.gpuFirstVertex=-1;firstHit.meshGood=firstHit.meshComplete=false;
        firstHit.exact=0;
        stream.offer(firstHit.key);stream.reset(null);
        check(stream.poll()==null,"retired plan delivered a contact");
        check(stream.join(128)==null,"retired join");
        check(wave.work.size()<=12*5+20,"the wider survey gated the first contact");
        boolean left=false,right=false;
        for(LodTile tile:wave.work)if(tile.level==0){
            check(wave.finer(tile.tx,tile.tz,3)==0,"raw front blocked");
            double x=tile.tx*16+8-a.x(),z=tile.tz*16+8-a.z();
            double u=a.px()*(x*a.rx()+z*a.rz())/(x*a.fx()+z*a.fz());
            if(u<-.64)left=true;
            if(u>.64)right=true;
        }
        check(left&&right,"wave did not cross the old center boundary");
        LodPanSurfaces display=new LodPanSurfaces();
        check(!display.observe(a),"no earlier eye");
        LodTile retained=wave.front.get(0);
        LodLongSet shown=new LodLongSet();shown.add(retained.key);
        check(display.observe(frame(yaw+.55,1).aim(.5,175.1,.5,lens)),"pan rejected");
        display.capture(wave,shown,java.util.List.of());
        display.capture(wave,shown,java.util.List.of());
        check(display.size()==1&&display.key(0)==retained.key,"unshown or duplicate address");
        // Replay a finished ordinary raw owner that left both interest
        // lists on a 16x pitch change. A stale list, a nearby native
        // handoff and a coarser on-screen tile are not new candidates.
        LodTile treeRaw=new LodTile(0,8,-102),outside=new LodTile(0,9,-102);
        LodTile local=new LodTile(0,0,0),coarse=new LodTile(1,4,-51);
        var lastView=java.util.List.of(treeRaw,treeRaw,outside,local,coarse);
        shown.add(treeRaw.key);shown.add(local.key);shown.add(coarse.key);
        display.capture(wave,shown,lastView);
        check(display.size()==2&&display.key(1)==treeRaw.key,"lost regular raw owner");
        display.capture(null,shown,lastView);
        check(display.size()==2&&display.key(0)==treeRaw.key,"plan gap withdrew regular raw");
        check(!wave.keys.contains(treeRaw.key),"display address created demand");
        LodTile late=new LodTile(0,28,-169);
        shown.add(late.key);
        display.onFrustum(shown,java.util.List.of(local,late,treeRaw));
        display.onFrustum(shown,java.util.List.of(late));
        check(display.size()==3&&display.key(2)==late.key,"lost newly framed owner at swap");
        check(!display.observe(frame(yaw+180,1).aim(.5,175.1,.5,lens))&&display.size()==0,"snap carried old view");
        display.onFrustum(shown,java.util.List.of(late));
        check(display.size()==0,"swap rearmed a snapped view");
        LodTile transientView=new LodTile(0,23,-108);
        shown.add(transientView.key);
        display.observe(a);
        display.onFrustum(shown,java.util.List.of(transientView));
        display.onFrustum(shown,java.util.List.of(local));
        check(display.size()==0,"stationary view retained ordinary work");
        display.observe(frame(yaw+.55,1).aim(.5,175.1,.5,lens));
        display.capture(null,shown,java.util.List.of(local));
        check(display.size()==1&&display.key(0)==transientView.key,"temporary frustum lost");
        display.clear();
        display.observe(a);display.capture(wave,shown,java.util.List.of());
        check(!display.observe(frame(yaw,1).aim(10,175.1,.5,lens))&&display.size()==0,"movement reused eye");
        display.observe(a);display.capture(wave,shown,java.util.List.of());
        check(display.observe(frame(yaw,lens*.9).aim(.5,175.1,.5,lens/2)),"outgoing wheel step");
        display.capture(wave,shown,lastView);
        check(display.wheelZoom()==lens&&display.size()==4,"wheel lost visible raw or intermediate owner");
        check(display.observe(frame(yaw,lens/2).aim(.5,175.1,.5,lens/2))&&display.size()==4,
                "end of animation erased detail");
        check(display.observe(frame(yaw,lens/2).aim(.5,175.1,.5,lens/4))&&display.wheelZoom()==lens/2,
                "multiple steps kept the original zoom");
        check(display.observe(frame(yaw,1).aim(.5,175.1,.5,lens))&&display.size()==4,"reversal lost detail");
        check(!display.observe(null)&&display.size()==0&&display.wheelZoom()==0,"release kept wheel detail");
        display.observe(a);display.capture(wave,shown,java.util.List.of());
        check(!display.observe(null)&&display.size()==0,"inactive or pressure pin");
        // Supply none of the just-requested children. The next radial wave
        // must still be able to serve an independent sector and keep every
        // pending request rather than tearing it down behind a stalled tile.
        LodHorizonFocus.Plan more=null;
        for(int i=0;i<180&&more==null;i++)more=waves.step(store,drawn,11500,0,Long.MAX_VALUE);
        check(more!=null&&more.work.size()>wave.work.size(),"blocked wave became a global barrier");
        for(LodTile t:wave.work)check(more.keys.contains(t.key),"overlap dropped active work");
        check(more.work.size()<=64*5,"raw stage exceeded its bound");
        if(lens==64){
            check(waves.beltCount()>0&&waves.beltCount()<=112,"missing or oversized cold uncertainty band");
            check(!LodAimWaves.enoughLand(4095,63)&&!LodAimWaves.enoughLand(31,4095)
                    &&LodAimWaves.enoughLand(4095,127),"open-water or partial sector vote");
            check(LodAimWaves.compactBand(175,5)&&!LodAimWaves.compactBand(175,3)
                    &&!LodAimWaves.compactBand(400,6),"compact angular width vote");
            int[] rawBudget={12,24,64,132,177,218,246,268};
            for(int band=0;band<=112;band++){
                int previous=12+band;
                for(int step=1;step<rawBudget.length;step++){
                    int next=LodAimWaves.rawLimit(step,band);
                    check(next>previous&&next<=268,"inactive survey or excess peak");
                    if(step==1)check(next-previous>=12,"missed full-width stripe");
                    if(band==0)check(next==rawBudget[step],"held view address budget changed");
                    previous=next;
                }
                check(previous==268,"lost final accuracy budget");
                for(int witnessed=0;witnessed<=band;witnessed++){
                    for(int step=1;step<8;step++){
                        int proposal=LodAimWaves.reviewedLimit(step,band,witnessed);
                        int base=LodAimWaves.rawLimit(step,band);
                        check(proposal>=base&&proposal<=base+band-witnessed&&proposal<=380,
                                "unbounded review or lost work");
                        if(step<=3)check(proposal==base,"late review preempted first contacts");
                    }
                    check(LodAimWaves.reviewedLimit(7,band,witnessed)==268+band-witnessed,
                            "missed packet displaced final visible detail");
                }
            }
            double[] peaks={1200,1250,1700,1720,1750,1760};
            check(LodAimWaves.sampledRow(peaks,6,1216)&&LodAimWaves.sampledRow(peaks,6,1664)
                    &&!LodAimWaves.sampledRow(peaks,6,1450),"disconnected peaks joined over valley");
            check(more.firstReads.size()%4==0&&more.firstReads.containsAll(more.contacts),"incomplete source stripe");
            for(int i=0;i<more.firstReads.size();i+=4){
                LodTile base=more.firstReads.get(i);
                for(int j=0;j<4;j++){
                    LodTile sibling=more.firstReads.get(i+j);
                    check(sibling.level==0&&sibling.tx==base.tx+(j&1)&&sibling.tz==base.tz+(j>>1)
                            &&more.firstSource(sibling.tx,sibling.tz,firstPress+800_000_000L),"split raw dependency");
                }
            }
            check(waves.feedingBelt(firstPress+900_000_000L)&&!waves.feedingBelt(firstPress+1_360_000_000L),"first feed did not expire");
            check(waves.openingRaw(firstPress+900_000_000L)&&!waves.openingRaw(firstPress+1_500_000_000L),"stale empty-region lane");
            // Contacts in the plan stay in front; the second lane covers
            // real 16-wide siblings between two 32-wide projected rows.
            stream.reset(more,a);
            for(LodTile tile:more.work)stream.offer(tile.key);
            for(LodTile tile:more.contacts)check(stream.poll()==tile,"packet displaced direct contact");
            int between=0;
            for(LodTile tile:more.work)if(tile.level==0&&!more.contacts.contains(tile)
                    &&LodContactStream.acrossLens(a,tile)){
                check(stream.poll()==tile,"missed in-lens packet sibling");between++;
            }
            check(between>0&&stream.poll()==null,"no mid-row packet or extra outside the cone");
            stream.reset(more);
            for(LodTile tile:more.work)if(!more.contacts.contains(tile))stream.offer(tile.key);
            check(stream.poll()==null,"expired packet reached held zoom");
            LodTile selected=more.contacts.get(0);
            check(more.firstSource(selected.tx,selected.tz,firstPress+900_000_000L)
                    &&!more.firstSource(selected.tx,selected.tz,firstPress+1_360_000_000L),"wrong arrival lifetime");
            check(!more.firstSource(1000,-1000,firstPress+900_000_000L),"admitted unrelated input");
            LodFirstArrivals arrivals=new LodFirstArrivals();
            StringBuilder order=new StringBuilder();
            for(char c:"ABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray())arrivals.add(()->order.append(c));
            for(char c:"0123456789".toCharArray())arrivals.first(()->order.append(c));
            check(arrivals.size()==36,"arrival pressure missed first inputs");
            for(Runnable job;(job=arrivals.poll())!=null;)job.run();
            check(arrivals.isEmpty()&&arrivals.delivered()==10&&order.toString().equals("0123A4567B89CDEFGHIJKLMNOPQRSTUVWXYZ"),"arrival order or starvation");
            arrivals=new LodFirstArrivals();
            order.setLength(0);
            for(char c:"abcdef".toCharArray())arrivals.support(()->order.append(c));
            for(char c:"123".toCharArray())arrivals.first(()->order.append(c));
            for(char c:"AB".toCharArray())arrivals.add(()->order.append(c));
            check(arrivals.size()==11,"support hidden from backpressure");
            for(Runnable job;(job=arrivals.poll())!=null;)job.run();
            check(order.toString().equals("123aAbcdeBf")&&arrivals.normalCount()==2
                    &&arrivals.bridgeCount()==6&&arrivals.delivered()==3,"support displaced a contact");
            var banks=new java.util.ArrayList<LodTile>();
            for(int j=0;j<24;j++)banks.add(new LodTile(3,-j,-1));
            var cold=new LodHorizonFocus.Plan(banks,null,500,null,null,true);
            var held=new LodHorizonFocus.Plan(banks,null,500,null,null,false);
            check(cold.bridgeSource(-8,-1,499)&&!cold.bridgeSource(-8,-1,500)
                    &&!cold.bridgeSource(-160,-1,499)&&!held.bridgeSource(-8,-1,499),"bridge eligibility");
            boolean west=false,east=false;
            for(LodTile t:more.work)if(t.level==0&&!wave.keys.contains(t.key)){
                double lateral=(t.tx*16+8-a.x())*a.rx()+(t.tz*16+8-a.z())*a.rz();
                if(lateral< -48)west=true;if(lateral>48)east=true;
                check(more.finer(t.tx,t.tz,3)==0,"no generation demand for real surface");
            }
            check(west&&east,"uncertainty band only covered center");
        }else check(waves.beltCount()==0,"16x full-frustum scan changed");
        waves.reset(null,0);
        check(!wave.contacts.isEmpty()&&!more.contacts.isEmpty(),"plan reused mutable survey state");
        check(!waves.due(Long.MAX_VALUE),"stale wave after reset");
        check(!waves.pressingCold(),"prior press leaked");
        check(waves.beltCount()==0,"old angular band after camera reset");
        check(!waves.feedingBelt(firstPress+500_000_000L),"expired first feed leaked into retarget");
        check(!waves.openingRaw(firstPress+500_000_000L),"old press kept opening regions");
        waves.reset(a,System.nanoTime()-500_000_000L);
        waves.begin(false);
        waves.begin(true);
        check(!waves.pressingCold(),"prepared eye re-entered small front");
        LodHorizonFocus.Plan warm=null;
        for(int i=0;i<180&&warm==null;i++)warm=waves.step(store,drawn,11500,0,Long.MAX_VALUE);
        check(warm!=null&&warm.work.size()>wave.work.size(),"prepared view did not start dense");
        check(waves.beltCount()==0,"pre-aim used the immediate ribbon");
        long held=System.nanoTime()-500_000_000L;
        waves.reset(a,held);
        waves.begin(false,true);
        LodHorizonFocus.Plan survey=null;
        for(int i=0;i<180&&survey==null;i++)survey=waves.step(store,drawn,11500,0,Long.MAX_VALUE);
        check(survey!=null&&survey.work.equals(warm.work)&&!waves.pressingCold(),
                "changed initial unzoomed survey");
        check(waves.beltCount()==0&&!waves.due(held+349_000_000L)&&waves.due(held+350_000_000L),
                "primed before deliberate dwell");
        LodHorizonFocus.Plan follow=null;
        for(int i=0;i<180&&follow==null;i++)follow=waves.step(store,drawn,11500,0,Long.MAX_VALUE);
        check(follow!=null&&follow.work.containsAll(survey.work),"steady survey lost completed addresses");
        check((waves.beltCount()>0)==(lens==64),"incorrect steady eye packet");
        waves.reset(a,held);
        waves.begin(false,false);
        for(int i=0;i<80;i++)waves.step(store,drawn,11500,0,Long.MAX_VALUE);
        check(waves.beltCount()==0,"retarget of held lens primed an opening");
        LodHorizonFocus focus=new LodHorizonFocus();
        focus.update(frame(yaw,1).aim(0.5,175.1,0.5,lens),1);
        LodHorizonFocus.Plan first=null,next=null;
        for(int i=0;i<90&&first==null;i++)first=focus.step(store,drawn,11500,0,Long.MAX_VALUE);
        check(first!=null&&!first.work.isEmpty(),"near-only demand");
        for(LodTile tile:first.work){
            java.util.Arrays.fill(tile.flags,(byte)(LodTile.KNOWN|LodTile.CENTER));
            java.util.Arrays.fill(tile.height,(short)102);
            tile.known=tile.exact=256;drawn.add(tile.key);
        }
        focus.review(1_700_000_000L,first);
        for(int i=0;i<90&&focus.pending();i++)next=focus.step(store,drawn,11500,0,Long.MAX_VALUE);
        check(next!=null,"near-only review");
        int count=0;
        for(LodTile tile:next.work)if(tile.level==0){
            check(next.finer(tile.tx,tile.tz,3)==0,"lost raw demand");
            check(Math.abs(tile.tz)<720&&tile.tz*(yaw==0?1:-1)>0,"rear demand");
            if(count<LodHorizonFocus.Plan.FRONT_LIMIT)check(next.front.get(count)==tile,"lost crest order");
            ++count;
        }
        check(count>0&&count<=LodHorizonFocus.SINGLES,"no bounded L0 ridge");
        check(next.front.size()==Math.min(count,LodHorizonFocus.Plan.FRONT_LIMIT),"foreground cap");
    }

    private static void reliefFan(double yaw){
        LodHorizonFocus.Aim a=frame(yaw,1).aim(0.5,175.1,0.5,64);
        LodReliefFan.Sweep sweep=new LodReliefFan.Sweep(a,3400,65536);
        check(sweep.step(System.nanoTime()-1)==null,"planner ignored its slice");
        LodReliefFan fan=sweep.step(Long.MAX_VALUE);
        check(fan.count()>1850&&fan.length()<=2304,"unbounded or empty pilot");
        check(new LodReliefFan.Sweep(a,3400,3500).step(Long.MAX_VALUE).count()==0,"survey outside radius");
        int distant=0;
        LodHorizonFocus.Plan test=new LodHorizonFocus.Plan(java.util.List.of(),null,0,null,fan);
        LodLongSet keys=new LodLongSet();
        boolean left=false,right=false;
        for(int i=0;i<fan.length();i++){
            long key=fan.address(i);
            if(key==0)continue;
            check(keys.add(key),"duplicate pilot");
            int x=chunkKeyX(key),z=chunkKeyZ(key);
            double range=((x<<4)+8-a.x())*a.fx()+((z<<4)+8-a.z())*a.fz();
            if(range>15_000)distant++;
            check(range>3600&&range<18_032,"invalid range");
            check(test.finer(x,z,-1)==3&&test.finer(x,z,7)==3&&test.finer(x,z,1)==1,
                    "survey masked real detail");
            if(i<2){
                double w=((x<<4)+8-a.x())*a.rx()+((z<<4)+8-a.z())*a.rz();
                if(w< -140)left=true;if(w>140)right=true;
            }
        }
        check(left&&right&&keys.size()==fan.count(),"pilot missed a side");
        check(distant>200,"distant arc omitted");
        check(test.work.isEmpty()&&test.keys.isEmpty()&&test.finer(0,0,-1)==-1,
                "probe gained draw/mesh authority");
        LodTile t=new LodTile(3,-1,-1);
        java.util.Arrays.fill(t.flags,(byte)LodTile.KNOWN);
        check(LodReliefFan.highest(t,-1,-1)==-1,"provisional copy used");
        for(int i:new int[]{238,239,254})t.flags[i]|=LodTile.CENTER;
        check(LodReliefFan.highest(t,-1,-1)==-1,"partial input used");
        t.flags[255]|=LodTile.CENTER;t.height[239]=105;
        check(LodReliefFan.highest(t,-1,-1)==239,"wrong negative chunk or top");
        check(LodReliefFan.highest(t,-2,-1)==-1,"adjacent chunk borrowed surveyed input");
        var input=new java.util.ArrayList<LodTile>();
        LodLongSet measured=new LodLongSet();
        for(int i=0;i<63;i++){
            LodTile patch=new LodTile(3,i,-7);
            input.add(patch);
            if(i>=40)measured.add(patch.key);
        }
        var order=LodAimWaves.interleave(input,measured);
        check(order.size()==input.size()&&order.containsAll(input),"lost support or duplicated scheduling");
        check(order.subList(0,20).equals(input.subList(0,20)),"first stripe changed");
        check(order.get(20)==input.get(40)&&order.get(22)==input.get(42)&&order.get(23)==input.get(20),
                "measured rise stuck or preceding supports starved");
    }

    private static void transferCheck(){
        for(int l=0;l<=15;l++)for(int i=0;i<16;i++)for(int d=0;d<4;d++){
            int edge=i+(d&1);
            boolean ordinary=l<=2&&edge%(16>>l)==0;
            boolean wave=l<=3?edge%(16>>l)==0:edge==0||edge==16;
            check(LodMesher.sealedEdge(l,false,i,i,d)==ordinary,"changed ordinary walls");
            check(LodMesher.sealedEdge(l,true,i,i,d)==wave,"missing surface wall");
            check(LodMesher.closedGroundEdge(l,false,false,i,i,d)==ordinary,"default got a zoom edge");
            for(int k=0;k<16;++k){
                int along=(d<2?i:k)+(d&1);
                boolean close=l<=2?along%(16>>l)==0:along==0||along==16||(l>=10&&(along&3)==0);
                check(LodMesher.closedGroundEdge(l,false,true,i,k,d)==close,"outer dry interface");
            }
        }
        check(LodMesher.closedGroundEdge(10,false,true,0,7,0)
            && !LodMesher.closedGroundEdge(10,false,true,1,7,0),"coarse outer bank");
        check(LodMesher.closedGroundEdge(4,false,true,0,11,0)
            && LodMesher.closedGroundEdge(4,false,true,0,12,0)
            && !LodMesher.closedGroundEdge(4,false,true,1,12,0),"coastal L7/L4 join");
        LodTile held=new LodTile(2,2,-3);
        held.meshedSourceVersion=held.dataVersion;
        held.meshInputVersion++;
        check(held.canRetainPatch(0,0)&&!held.canRetainPatch(8192,0),"seam only; reject anchor changes");
        held.dataVersion++;
        check(!held.canRetainPatch(0,0),"never retain an edited patch on the seam rule");
        LodTile smooth=new LodTile(4,2,-3);
        smooth.meshedSourceVersion=smooth.dataVersion;
        check(!smooth.canRetainPatch(0,0),"coarse filtering also reads neighbors");
        LodTile shelf=new LodTile(3,2,-28);
        shelf.meshGood=shelf.meshComplete=shelf.waveEdges=true;
        shelf.gpuAnchorX=shelf.gpuAnchorZ=shelf.gpuFirstVertex=0;
        shelf.dataVersion=shelf.meshedSourceVersion=100;
        shelf.meshInputVersion=340;shelf.meshedVersion=339;
        shelf.dataVersion++;shelf.noteRefinement(LodSample.SOURCE_GENERATED,0,1000);
        check(shelf.handoffSupport(0,0,1050)&&!shelf.canRetainPatch(0,0),"no support handoff or skipped rebuild");
        shelf.dataVersion++;shelf.noteRefinement(LodSample.SOURCE_GENERATED,0,1200);
        check(shelf.handoffSupport(0,0,1299)&&!shelf.handoffSupport(0,0,1300)
                &&!shelf.handoffSupport(0,0,999)&&!shelf.handoffSupport(8192,0,1201),"renewal, clock or origin leak");
        shelf.meshedSourceVersion=101;
        check(shelf.handoffSupport(0,0,1250),"intermediate real upload lost support");
        shelf.dataVersion++;
        check(!shelf.handoffSupport(0,0,1250),"unrecorded edit retained");
        shelf.dataVersion++;shelf.noteRefinement(LodSample.SOURCE_GENERATED,0,1251);
        check(!shelf.handoffSupport(0,0,1252),"version gap erased");
        for(int kind:new int[]{LodSample.SOURCE_CLIENT,-1,LodSample.SOURCE_GENERATED}){
            shelf.meshedSourceVersion=shelf.dataVersion;
            shelf.dataVersion++;shelf.noteRefinement(LodSample.SOURCE_GENERATED,0,1400);
            shelf.dataVersion++;shelf.noteRefinement(kind,kind==LodSample.SOURCE_GENERATED?3:0,1405);
            check(!shelf.handoffSupport(0,0,1406),"mixed sample retained");
        }
        for(int l=1;l<=7;l++){
            LodTile owner=new LodTile(7,-1,0);
            int tx=-1,tz=(1<<l)-1;
            LodTile child=new LodTile(7-l,tx,tz);
            var cuts=new java.util.IdentityHashMap<LodTile,LodSurfaceCut>();
            check(!LodSurfaceCut.transfer(owner,0x7fff,child,cuts)&&cuts.isEmpty(),"native proof wins");
            check(LodSurfaceCut.transfer(owner,65535,child,cuts),"direct cut "+l);
            check(!LodSurfaceCut.transfer(owner,65535,child,cuts),"duplicate cut");
            owner.surfaceCut=cuts.get(owner);
            check(!owner.fullDraw()&&LodSurfaceCut.area(owner)+LodSurfaceCut.area(child)==2048L*2048,"area "+l);
            for(int z=0;z<128;z++)for(int x=-128;x<0;x++){
                boolean childOwns=(x>>child.level)==tx&&(z>>child.level)==tz;
                check(childOwns!=owner.drawCoversChunk(x,z),"single owner at negative coordinates");
            }
        }
        LodTile p=new LodTile(8,0,0);
        check(!LodSurfaceCut.transfer(p,65535,new LodTile(0,0,0),new java.util.IdentityHashMap<>()),"unsupported gap");
        // Parent -> support -> raw tile, committed in the same list.
        LodTile mid=new LodTile(3,1,0),leaf=new LodTile(0,8,0);
        var cuts=new java.util.IdentityHashMap<LodTile,LodSurfaceCut>();
        check(LodSurfaceCut.transfer(p,65535,mid,cuts)&&LodSurfaceCut.transfer(mid,65535,leaf,cuts),"nested cut");
        p.surfaceCut=cuts.get(p);mid.surfaceCut=cuts.get(mid);
        check(!p.drawCoversChunk(8,0)&&!mid.drawCoversChunk(8,0)&&mid.drawCoversChunk(9,0)
                &&p.drawCoversChunk(7,0)&&leaf.drawCoversChunk(8,0),"nested owner conflict");
        check(LodSurfaceCut.area(p)+LodSurfaceCut.area(mid)+LodSurfaceCut.area(leaf)==4096L*4096,"lost nested area");
    }

    private static void rimCheck(){
        LodTile shelf=new LodTile(5,-1,0);
        shelf.cutFaces=new LodSurfaceCut.Shelf();
        long snow=LodSurfaceCut.material(369,0xff996633),dirt=LodSurfaceCut.material(4,0xff775533);
        long rock=LodSurfaceCut.material(123,0xff553311);
        for(int i=0;i<256;i++){
            shelf.setCell(i,101,0xff886633,0xff885533,16,16,(byte)(LodTile.KNOWN|LodTile.CENTER));
            shelf.cutFaces.put(i,83*8-1,snow,dirt,rock);
        }
        shelf.meshedSourceVersion=shelf.dataVersion;
        shelf.meshedVersion=9;
        var cuts=new java.util.IdentityHashMap<LodTile,LodSurfaceCut>();
        check(LodSurfaceCut.transfer(shelf,65535,new LodTile(3,-3,1),cuts),"left lake panel");
        check(LodSurfaceCut.transfer(shelf,65535,new LodTile(3,-2,1),cuts),"right lake panel");
        LodSurfaceCut cut=cuts.get(shelf);
        int words=cut.rimWords(shelf),directions=0,span=0;
        check(words%12==0&&words>0,"incomplete bands");
        for(int i=0;i<words;i+=12){
            int[] packet=cut.rimData();
            int x=packet[i]&65535,z=packet[i+1]&65535;
            int dir=packet[i+3]>>>24;
            directions|=1<<dir;span+=(packet[i+1]>>>16)&127;
            int top=83*8-1;
            int fill=top-8,deep=top-35*8;
            check(packet[i+2]==((top<<16)|fill)&&(packet[i]>>>16)==369&&(packet[i+3]&0xffffff)==0x996633,
                    "unfiltered, repeated or mismatched snow rim");
            check(packet[i+6]==((fill<<16)|deep)&&(packet[i+4]>>>16)==4,"soil seam or material");
            check(packet[i+10]==(deep<<16)&&(packet[i+8]>>>16)==123,"rock seam or material");
            check((dir>=2||x==128||x==384)&&(dir<2||z==128||z==256),"internal or outer owner wall");
        }
        check(directions==15&&span==768,"missing or duplicated perimeter");
        check(words==cut.rimWords(shelf),"unstable replay");
        // The exact same coastline must be watertight if selection
        // first gives it to the ordinary 4x4 fallback instead.
        shelf.drawCoverageMask=65535^32^64;
        LodSurfaceCut regular=LodSurfaceCut.backing(shelf);
        check(regular!=null&&regular.holes==null&&regular.rimWords(shelf)==words,"ordinary rim");
        check(java.util.Arrays.equals(regular.rimData(),0,words,cut.rimData(),0,words),"mask-dependent material");
        shelf.drawCoverageMask=65535^32;
        check(regular.rimWords(shelf)*3==words*2,"obsolete quarter aperture");
        var mixed=new java.util.IdentityHashMap<LodTile,LodSurfaceCut>();
        check(LodSurfaceCut.transfer(shelf,shelf.drawCoverageMask,new LodTile(3,-2,1),mixed),"mixed quarter");
        check(mixed.get(shelf).rimWords(shelf)==words,"mixed double wall");
        check(regular.rimWords(shelf,false)==0&&regular.rimWords(shelf,true)>0,"handoff cache leak");
        shelf.drawCoverageMask=65535;
        check(LodSurfaceCut.backing(shelf)==null,"whole owner");
        check(!LodSurfaceCut.outsideHandoff(shelf,128,128)&&LodSurfaceCut.outsideHandoff(shelf,3120,100),
                "native handoff guard");
        // An incoming sample or an upload wait changes neither the top nor
        // its matching side. Replay from scratch so a stale cache cannot pass.
        shelf.dataVersion++;
        java.util.Arrays.fill(shelf.topState,(short)(9<<4));
        java.util.Arrays.fill(shelf.aux,0x334455);
        shelf.gpuLayoutRevision++;
        check(cut.rimWords(shelf)==words&&(cut.rimData()[3]&0xffffff)==0x996633,
                "mixed input material with resident geometry");
        shelf.cutFaces=new LodSurfaceCut.Shelf();
        for(int i=0;i<256;i++)shelf.cutFaces.put(i,64*8,rock,rock,rock);
        shelf.gpuLayoutRevision++;
        check(cut.rimWords(shelf)==words/3&&cut.rimData()[2]==((64*8)<<16)&&(cut.rimData()[0]>>>16)==123,
                "old shelf survived replacement");
        // The already emitted part of a wall must not be shaded twice,
        // including when its former neighbor was a liquid surface.
        for(int z=4;z<8;z++)for(int x=4;x<12;x++){
            if(x<8)shelf.cutFaces.wetEdge(x+z*16,58*8-1);
            else shelf.cutFaces.put(x+z*16,55*8,rock,rock,rock);
        }
        ++shelf.gpuLayoutRevision;
        int w=cut.rimWords(shelf),wet=0,dry=0;
        for(int i=0;i<w;i+=4){
            int upper=cut.rimData()[i+2]>>>16;
            if(upper==58*8-1)wet++;else if(upper==55*8)dry++;
            else throw new AssertionError("repeated resident wall at "+upper);
        }
        check(w==words/3&&wet==dry&&wet>0,"asymmetric adjacent edge heights");
        shelf.gpuLayoutRevision++;
        shelf.cutFaces=LodSurfaceCut.Shelf.EMPTY;
        check(cut.rimWords(shelf)==0,"extra water geometry");
        shelf.cutFaces=null;
        check(cut.rimWords(shelf)==0,"reclaimed shelf still used");
    }

    private static void exactNeighbors(){
        for(int level:new int[]{3,0,4})for(boolean packed:new boolean[]{false,true}){
            LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
            store.maxLevel=4;
            LodTile tile=store.getOrCreate(level,-2,1,0),west=store.getOrCreate(level,-3,1,0);
            for(LodTile t:new LodTile[]{tile,west})for(int i=0;i<256;i++)
                t.setCell(i,72,0xff886633,0xff885533,2<<4,3<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));
            var input=new LodMesher.Input(store,tile,LodMesher.captureHeights(store,tile),
                    0,0,true,false,packed,level==3,true);
            LodMesher mesher=new LodMesher();
            var first=mesher.build(input);
            store.rememberRim(tile,input);
            store.beginRims(Long.MAX_VALUE);
            int version=tile.meshInputVersion;
            // Update the neighbor's opposite edge. No vertex in
            // this tile, not even a corner AO term, can observe it.
            west.height[7*16]=111;
            store.markChanged(west,true,0);
            var again=mesher.build(new LodMesher.Input(store,tile,LodMesher.captureHeights(store,tile),
                    0,0,true,false,packed,level==3,true));
            check(first.dataLength==again.dataLength&&java.util.Arrays.equals(first.data,0,first.dataLength,
                    again.data,0,again.dataLength),"unchanged join altered geometry");
            if(level==4){
                check(tile.meshInputVersion>version,"smoothed interiors reused local proof");
                continue;
            }
            check(tile.meshInputVersion==version,"L"+level+" opposite edge forced an identical mesh");
            // A single higher source on the actual join changes
            // ambient occlusion even with closed dry sides.
            west.height[7*16+15]=111;
            store.markChanged(west,true,0);
            var dirty=mesher.build(new LodMesher.Input(store,tile,LodMesher.captureHeights(store,tile),
                    0,0,true,false,packed,level==3,true));
            check(tile.meshInputVersion>version,"shared height failed to invalidate");
            check(first.dataLength!=dirty.dataLength||!java.util.Arrays.equals(first.data,0,first.dataLength,
                    dirty.data,0,dirty.dataLength),"test shared edge did not alter geometry");
        }
    }

    // Verify actual emitted walls between a real ocean and ordinary
    // dry ground. A percentage of a 4096-block cell is taller than
    // the bank; it cannot also be the minimum height of its face.
    private static void farCoast(){
        for(int level:new int[]{12,15,10})for(boolean packed:new boolean[]{false,true}){
            LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
            store.maxLevel=level;
            LodTile tile=store.getOrCreate(level,0,0,0);
            float[] relief=new float[256];
            float[][] edges=new float[4][16];
            for(int i=0;i<256;i++){
                boolean wet=(i&15)<8;
                int h=wet?63:77;
                relief[i]=h;
                tile.setCell(i,h,0xff88cc33,0xff987654,(wet?9:2)<<4,3<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));
            }
            for(float[] edge:edges)java.util.Arrays.fill(edge,79);
            var in=new LodMesher.Input(store,tile,new LodMesher.Heights(relief,edges),
                    0,0,true,false,packed,false,true);
            var result=new LodMesher().build(in);
            var data=java.nio.ByteBuffer.wrap(result.data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int c=1<<level,stride=packed?LodMesher.PACKED_VERTEX_BYTES:LodMesher.VERTEX_BYTES;
            int n=0;
            for(int i=result.faceCounts[0];i<result.faceCounts[0]+result.faceCounts[1];i+=4){
                int j=i*stride;
                if(Math.abs(data.getFloat(j)-8f*c)>.1f)continue;
                if(data.getFloat(j+4)>63||data.getFloat(j+stride+4)<64.5f)continue;
                if(data.getFloat(j+8)<8.5f*c||data.getFloat(j+2*stride+8)>8.5f*c)continue;
                check(data.getFloat(j+4)>=0,"negative coast side");
                ++n;
            }
            check(n==1,"L"+level+" has "+n+" real coast sides across the 64.5 block ray");
            // Neighbor reports height 79, but its ordinary same-tier
            // mesh can be masked out by a lower real foreground owner.
            // The last dry column still owns this ray. The opposite
            // liquid edge must not acquire a fake wall.
            int start=result.faceCounts[0],outer=0;
            for(int i=start;i<start+result.faceCounts[1];i+=4)
                check(data.getFloat(i*stride)>0,"external ocean wall");
            start+=result.faceCounts[1];
            for(int i=start;i<start+result.faceCounts[2];i+=4){
                int j=i*stride;
                if(Math.abs(data.getFloat(j)-16f*c)>.1f)continue;
                if(data.getFloat(j+4)>63||data.getFloat(j+stride+4)<64.5f)continue;
                if(data.getFloat(j+8)>8.5f*c||data.getFloat(j+2*stride+8)<8.5f*c)continue;
                check(data.getFloat(j+4)>=0,"negative exterior side");
                ++outer;
            }
            check(outer==1,"L"+level+" has "+outer+" exterior coast sides across the 64.5 block ray");
        }
    }

    // A delayed L11 ocean can replace only the next quarter of a
    // complete L12 parent. Its dry j=7 cell must still close the
    // visible interval at z=-294912, even if j=8 in the PARENT is
    // just as tall. Verify the actual uploaded geometry against the
    // ordinary shader's half-open mask, including both signs and axes.
    private static void quarterCoast(){
        for(int level:new int[]{12,10,15})for(boolean packed:new boolean[]{false,true})
        for(int tileCoord:new int[]{-5,0,-1,5})for(boolean zoom:new boolean[]{true,false}){
            LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
            store.maxLevel=level;
            LodTile tile=store.getOrCreate(level,tileCoord==-5?0:tileCoord,tileCoord,0);
            float[] relief=new float[256];
            float[][] edges=new float[4][16];
            java.util.Arrays.fill(relief,79);
            for(float[] edge:edges)java.util.Arrays.fill(edge,79);
            for(int k=0;k<256;k++)
                tile.setCell(k,79,0xff88cc33,0xff987654,2<<4,3<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));
            var in=new LodMesher.Input(store,tile,new LodMesher.Heights(relief,edges),
                    0,0,true,false,packed,false,zoom);
            var mesh=new LodMesher().build(in);
            var data=java.nio.ByteBuffer.wrap(mesh.data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int c=1<<level,stride=packed?LodMesher.PACKED_VERTEX_BYTES:LodMesher.VERTEX_BYTES;
            int start=mesh.faceCounts[0];
            for(int dir=0;dir<4;dir++){
                int count=mesh.faceCounts[dir+1],axis=dir<2?0:8;
                float origin=(dir<2?tile.tx:tile.tz)*(16f*c);
                float ray=(dir<2?tile.tz:tile.tx)*(16f*c)+.285f*c;
                for(int edge:new int[]{8,4,12,7}){
                    int walls=0,owned=0;
                    for(int i=start;i<start+count;i+=4){
                        int p=i*stride;
                        float n=data.getFloat(p+axis),a=data.getFloat(p+8-axis),b=data.getFloat(p+stride*2+8-axis);
                        if(Math.abs(n-origin-edge*c)>c/256f||ray<Math.min(a,b)||ray>Math.max(a,b))continue;
                        if(data.getFloat(p+4)>68||data.getFloat(p+stride+4)<68)continue;
                        ++walls;
                        int q=(int)Math.floor((n-origin)/(4f*c));
                        if(q==(edge-(dir&1))/4)++owned;
                    }
                    int expected=zoom&&edge%4==0?1:0;
                    check(walls==expected&&owned==expected,"L"+level+" edge="+edge+" dir="+dir
                            +" wall="+walls+" owned="+owned+" expected="+expected);
                }
                start+=count;
            }
        }
    }

    private static void oceanRing(){
        for(int level:new int[]{3,4,5,7,9,10})for(boolean packed:new boolean[]{false,true}){
            LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
            store.maxLevel=level;
            LodTile tile=store.getOrCreate(level,0,0,0);
            for(int k=0;k<256;k++)
                tile.setCell(k,63,0xff1188cc,0xff223344,9<<4,3<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));
            float h=63-1f/9;
            float[][] edges=new float[4][16];
            for(float[] edge:edges)java.util.Arrays.fill(edge,h);
            int c=1<<level,stride=packed?LodMesher.PACKED_VERTEX_BYTES:LodMesher.VERTEX_BYTES;
            for(boolean zoom:new boolean[]{false,true}){
                var in=new LodMesher.Input(store,tile,new LodMesher.Heights(null,edges),
                        0,0,true,false,packed,false,zoom);
                var mesh=new LodMesher().build(in);
                boolean ring=zoom&&level>=4&&level<=9;
                check(mesh.faceCounts[0]==4*(ring?61:1),"L"+level+" ocean tops "+mesh.faceCounts[0]);
                check(mesh.vertexCount==mesh.faceCounts[0],"ocean grew a wall");
                var data=java.nio.ByteBuffer.wrap(mesh.data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                int[] occupancy=new int[256];
                for(int i=0;i<mesh.vertexCount;i+=4){
                    float lo=Float.POSITIVE_INFINITY,hi=Float.NEGATIVE_INFINITY;
                    float back=lo,front=hi;
                    for(int j=i;j<i+4;j++){
                        float x=data.getFloat(j*stride),y=data.getFloat(j*stride+4),z=data.getFloat(j*stride+8);
                        check(Math.abs(y-h)<.001f,"ocean height");
                        lo=Math.min(lo,x);hi=Math.max(hi,x);back=Math.min(back,z);front=Math.max(front,z);
                    }
                    int x=Math.round(lo/c),z=Math.round(back/c),w=Math.round(hi/c)-x,d=Math.round(front/c)-z;
                    if(ring)check(w==1&&d==1||x==1&&z==1&&w==14&&d==14,"split ocean interior");
                    for(int a=x;a<x+w;a++)for(int b=z;b<z+d;b++)occupancy[b*16+a]++;
                }
                for(int count:occupancy)check(count==1,"ocean cell duplicate or missing");
            }
        }
    }

    public static void main(String[] args)throws Exception{
        transferCheck();
        LodMeshHeightSnapshotCheck.initializeBlocks();
        farCoast();
        quarterCoast();
        oceanRing();
        exactNeighbors();
        rimCheck();
        float water=63-1f/9;
        float[] shore={-1,water,water,63,water+1,63-1f/8};
        check(LodMesher.waterLip(shore,1,2,water)+.005f==1f/16,"continuous ocean contact");
        for(int j:new int[]{0,3,4,5})check(LodMesher.waterLip(shore,j,1,water)==0,"unknown/dry/ice/other height");
        check(LodMesher.waterLip(shore,1,3,water)==0,"merged coast overlap");
        boolean[] wet=new boolean[256];
        float[] offsets=new float[256],levels=new float[256];
        java.util.Arrays.fill(wet,true);
        java.util.Arrays.fill(offsets,-1f/9);
        java.util.Arrays.fill(levels,water);
        check(LodMesher.waterJoins(wet,offsets,levels,0,0,16,16,water)==0,"outer ownership changed");
        check(LodMesher.waterJoins(wet,offsets,levels,2,2,4,4,water)==15,"interior water crack");
        wet[17]=false;
        check(LodMesher.waterJoins(wet,offsets,levels,2,2,4,4,water)==11,"diagonal dry corner");
        levels[33]=water+1;
        offsets[38]=0;
        levels[99]=-1;
        check(LodMesher.waterJoins(wet,offsets,levels,2,2,4,4,water)==4,"height edge, ice or unknown overlap");
        Config.lodLoadingSpeed=1;
        for(int lens:new int[]{16,64})for(double yaw:new double[]{0,180})nearRidge(yaw,lens);
        check(LodZoom.selected()==4,"normal wheel selection");
        for(int i=0;i<=4;++i)check(Config.normalizeLoadingSpeed(i)==i,"unchanged loading mode");
        check(Config.normalizeLoadingSpeed(5)==4 && Config.normalizeLoadingSpeed(-1)==0,"RC1 migration");
        check(!java.util.Arrays.asList(getLoadingNames()).contains("Horizon")&&getLoadingNames().length==5
                &&"Zoom priority".equals(getLoadingNames()[4]),"single combined menu choice");
        LodAimBudget budget=new LodAimBudget();
        long now=1_000_000_000L;
        for(int i=0;i<3;++i)check(!budget.frame(now+=4_000_000L,true,false),"premature boost");
        check(budget.frame(now+=4_000_000L,true,false),"no boost");
        check(!budget.frame(now+=11_000_000L,true,false),"missed hitch");
        check(budget.applicationSlice()==600_000L,"hitch drain");
        check(!budget.spareRefill(0),"worker refill during hitch");
        check(budget.bridgeSlots(0,0,256)==0,"sparse bridge during hitch");
        check(budget.surveySlots(0,256,256)==0,"survey during hitch");
        check(!budget.packSurvey(0,512),"GPU packet during hitch");
        check(budget.turnedOver(8,300,8,768)==0,"turnover after hitch");
        for(int i=0;i<12;++i)check(!budget.frame(now+=4_000_000L,true,false),"cooldown");
        check(budget.applicationSlice()==1_150_000L,"safe recovery drain");
        check(budget.spareRefill(191)&&!budget.spareRefill(192),"bounded worker refill");
        check(budget.packSurvey(64,128)&&!budget.packSurvey(65,256)
                &&!budget.packSurvey(32,127),"GPU recovery envelope");
        check(budget.turnedOver(8,300,8,768)==8&&budget.turnedOver(55,300,8,768)==24
                &&budget.turnedOver(7,764,0,768)==4&&budget.turnedOver(10,416,61,768)==3
                &&budget.turnedOver(0,312,4,768)==0&&budget.turnedOver(8,900,0,768)==0,
                "inflated arrival credit");
        check(budget.bridgeSlots(0,0,256)==64&&budget.bridgeSlots(0,160,256)==32
                &&budget.bridgeSlots(160,32,256)==0&&budget.bridgeSlots(0,40,64)==0,
                "sparse bridge disregarded downstream or worker reserve");
        check(budget.surveySlots(0,256,256)==36&&budget.surveySlots(8,48,256)==24
                &&budget.surveySlots(0,64,64)==21&&budget.surveySlots(192,256,256)==0
                &&budget.surveySlots(0,7,64)==0&&budget.surveySlots(0,128,15)==0,
                "survey disregarded shared work, worker or downstream cap");
        for(int i=0;i<16;++i)budget.frame(now+=4_000_000L,true,false);
        check(budget.frame(now+=4_000_000L,true,false),"recovery");
        check(!budget.packSurvey(0,512),"GPU packet during full boost");
        check(!budget.frame(now+=4_000_000L,true,true)&&budget.brakes==2,"cache pressure");
        check(budget.applicationSlice()==600_000L,"pressure drain");
        check(!budget.spareRefill(0),"refill despite pressure");
        check(budget.bridgeSlots(0,0,256)==0,"sparse bridge during pressure");
        check(budget.surveySlots(0,256,256)==0,"survey despite pressure");
        check(!budget.packSurvey(0,512),"GPU packet despite pressure");
        check(!budget.frame(now+=4_000_000L,false,false),"retirement");
        check(!budget.spareRefill(0),"refill after retirement");
        check(!budget.packSurvey(0,512),"GPU packet after retirement");
        Config.lodLoadingSpeed=LodLoading.ZOOM_PRIORITY;
        check(LodZoom.selected()==16,"idle lens");
        LodZoom.scroll(1);LodZoom.scroll(1);
        check(LodZoom.selected()==64,"exact wheel stops");
        long t=1_000_000_000;
        double last=1;
        for(int i=0;i<=800;++i){
            double lens=LodZoom.animate(64,t+i*1_000_000L);
            check(lens>=last && (i==800?lens==64:lens<64),"transition");
            last=lens;
        }
        check(LodZoom.animate(1,t+801_000_000L)==1,"release");
        for(boolean curve:new boolean[]{false,true})for(int lens:new int[]{16,64}){
            Config.worldCurvature=curve;Config.worldCurvatureStrength=100;
            LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
            store.maxLevel=6;
            LodLongSet drawn=new LodLongSet();
            for(int tx=-34;tx<=34;tx++)for(int tz=-34;tz<=34;tz++){
                drawn.add(tileKey(6,tx,tz));
                // Exercise both missing data (16x) and a known surface with
                // a nearer high-contrast ridge (64x).
                if(lens==64 && tx>=0 && tz<0){
                    LodTile s=store.getOrCreate(6,tx,tz,0);
                    java.util.Arrays.fill(s.height,(short)(tx==5?110:64));
                    java.util.Arrays.fill(s.flags,LodTile.KNOWN);
                }
            }
            double yaw=-128.659808;
            LodHorizonFocus focus=new LodHorizonFocus();
            LodHorizonFocus.Aim original=frame(yaw,1).aim(240.5,175.12,328.5,lens);
            check(original!=null&&focus.update(original,t),"first aim");
            check(!focus.due(t+50_000_000L,false)&&focus.due(t,true)&&focus.due(t+110_000_000L,false),"dwell");
            for(double z:new double[]{1,1.3,4,8,lens})
                check(!focus.update(frame(yaw,z).aim(240.5,175.12,328.5,lens),t),"lens motion reset");
            LodHorizonFocus.Plan plan=null;
            for(int i=0;i<60&&plan==null;++i)plan=focus.step(store,drawn,32768,0,Long.MAX_VALUE);
            check(plan!=null&&!plan.work.isEmpty()&&plan.work.size()<=LodHorizonFocus.LIMIT,"bounded plan");
            check(plan.sourceSlots<=256*LodHorizonFocus.LIMIT,"slot limit");
            check(plan.finer(-20000,-20000,8)==8,"off-cone request");
            LodLongSet bridges=new LodLongSet();
            int inner=0,raw=0;
            for(LodTile tile:plan.work){
                int cx=tile.tx<<tile.level,cz=tile.tz<<tile.level;
                if(tile.level<3){
                    raw+=1<<(2*tile.level);
                    check(lens==64&&tile.level>0,"raw band");
                    int ancestor=tile.level+2;
                    check(bridges.contains(tileKey(ancestor,cx>>ancestor,cz>>ancestor)),"missing fine bridge");
                }else if(tile.level==3){
                    ++inner;
                    check(lens==64&&bridges.contains(tileKey(4,cx>>4,cz>>4)),"missing earlier bridge");
                }else check(tile.level==4||tile.level==5,"fallback mask depth");
                bridges.add(tile.key);
                check(plan.finer(cx,cz,6)<=tile.level&&plan.finer(cx,cz,2)<=2,"never coarsen source");
                check(cx>0&&cz<0,"behind or mirrored");
            }
            check(lens==16?inner==0:inner>0,"nested center detail");
            check(raw<=LodHorizonFocus.MAX_RAW_SLOTS && (lens==16?raw==0:raw>0),"raw cap/crest coverage");
            focus.review(t+500_000_000L,plan);
            check(!focus.pending(),"early second pass");
            if(lens==64){
                // Simulate publication of actual bridges before the second pass.
                for(LodTile parent:plan.work){
                    drawn.add(parent.key);
                    java.util.Arrays.fill(parent.flags,(byte)(LodTile.KNOWN|LodTile.CENTER));
                    parent.known=parent.exact=256;
                    java.util.Arrays.fill(parent.height,(short)87);
                }
                focus.review(t+1_700_000_000L,plan);
                check(focus.pending(),"review not started");
                LodHorizonFocus.Plan extra=null;
                for(int i=0;i<90&&focus.pending();++i)extra=focus.step(store,drawn,32768,0,Long.MAX_VALUE);
                if(extra!=null){
                    check(extra.work.size()<=plan.work.size()+LodHorizonFocus.EXTRA+LodHorizonFocus.SINGLES,"extra cap");
                    check(extra.sourceSlots<=plan.sourceSlots+LodHorizonFocus.EXTRA_SLOTS+LodHorizonFocus.SINGLES,"extra slots");
                    int singles=0;
                    for(LodTile tile:extra.work)if(tile.level==0){
                        ++singles;
                        check(extra.finer(tile.tx,tile.tz,6)==0,"L0 demand not visible to worker");
                        check(extra.keys.contains(tileKey(1,tile.tx>>1,tile.tz>>1))
                                ||extra.keys.contains(tileKey(2,tile.tx>>2,tile.tz>>2)),"missing near bridge");
                    }
                    check(singles<=LodHorizonFocus.SINGLES,"single cap");
                    for(LodTile originalTile:plan.work)check(extra.keys.contains(originalTile.key),"lost bridge");
                }
                focus.review(t+5_000_000_000L,plan);
                check(!focus.pending(),"unbounded review");
            }
            LodHorizonFocus.Returns history=new LodHorizonFocus.Returns();
            LodHorizonFocus.Aim back=frame(yaw+180,1).aim(240.5,175.12,328.5,lens);
            history.remember(original,plan.work,t);
            check(history.lookup(back,t)==null,"wrong return");
            history.remember(back,plan.work,t+1);
            LodLongSet restore=history.lookup(original,t+2);
            check(restore!=null,"lost first direction");
            for(LodTile tile:plan.work)
                check(restore.contains(tileKey(tile.level+1,tile.tx>>1,tile.tz>>1)),"missing retained ancestor");
            check(history.lookup(frame(yaw,1).aim(320,175.12,328.5,lens),t+2)==null,"return after travel");
            check(history.lookup(original,t+61_000_000_000L)==null,"expired history");
            history.clear();
            check(history.lookup(original,t+3)==null,"clear");
            check(focus.update(frame(yaw+180,1).aim(240.5,175.12,328.5,lens),t),"turn");
            check(focus.update(null,t)&&!focus.pending(),"cancel");
            check(focus.update(original,t)&&focus.update(frame(yaw,1).aim(512,175.12,328.5,lens),t),"move");
            System.out.printf("PASS curve=%b lens=%d targets=%d slots=%d raw=%d%n",curve,lens,plan.work.size(),plan.sourceSlots,raw);
        }
    }
}

package makamys.neodymium.lod;

import java.util.*;
import static makamys.neodymium.lod.LodMath.*;

/** Benchmark only. Sample draw levels on a fixed grid projected onto sea level.
 * This estimates changes to the footprint, not pixel differences or visibility behind ridges. */
final class LodZoomTimeline {
    private final long start;
    private final ArrayDeque<Entry> entries=new ArrayDeque<>();
    private final Map<Integer,Double> tiers=new LinkedHashMap<>();
    private final int[] levels=new int[32*18];
    private final double[] point=new double[2];
    private final long[] distanceBands=new long[6];
    private int steps,samples,idle,dropped;
    private double ready=-1,firstImprovement=-1;
    long requests,groups,branches,current;

    private record Entry(double t,int tier,double target,int tierPending,int tierTotal,int pendingZoomGroups,
                         int visibleZoomGroups,int genQueued,int genActive,int meshPending,double selectionWallMs,
                         int selectionSlices,boolean advanced,double viewportChangedArea){}

    LodZoomTimeline(long start){
        this.start=start;
        Arrays.fill(levels,-1);
    }

    void sample(boolean pending,boolean complete){
        if(pending){
            ++samples;
            if(LodGenerator.activeWorkers()==0)++idle;
        }
        if(complete&&ready<0)ready=(System.nanoTime()-start)/1e9;
    }

    void visible(int count,boolean capped,double distance){
        current+=count;
        if(!capped&&count>0){
            int band=0;
            while(band<5&&distance>=(1024<<band))++band;
            distanceBands[band]+=count;
        }
    }

    void commit(LodView view,double x,double y,double z,LodLongSet drawn,int tier,double target,
                int pending,int total,int pendingGroups,int visibleGroups,int mesh,long built,int slices,boolean advanced){
        long now=System.nanoTime();
        double seconds=(now-start)/1e9;
        int changed=0;
        for(int i=0;i<levels.length;++i){
            if(!view.groundSample((i%32+.5)/16-1,(i/32+.5)/9-1,y,point))continue;
            int bx=(int)Math.floor(x+point[0]),bz=(int)Math.floor(z+point[1]);
            for(int level=0;level<=MAX_LEVEL;++level){
                if(!drawn.contains(tileKey(level,bx>>(level+4),bz>>(level+4))))continue;
                if(levels[i]>=0&&levels[i]!=level){
                    ++changed;
                    if(level<levels[i]&&firstImprovement<0)firstImprovement=seconds;
                }
                levels[i]=level;
                break;
            }
        }
        double area=changed/(double)levels.length;
        if(tiers.putIfAbsent(tier,seconds)==null||area>.05)++steps;
        if(entries.size()==4096){entries.removeFirst();++dropped;}
        entries.add(new Entry(seconds,tier,target,pending,total,pendingGroups,visibleGroups,
                LodGenerator.queued.get(),LodGenerator.activeWorkers(),mesh,(now-built)/1e6,slices,advanced,area));
    }

    Map<String,Object> summary(){
        return Map.of("zoomTimeline",entries,"droppedEntries",dropped,"zoomTierSeconds",tiers,
                "zoomVisibleSteps",steps,"zoomFirstImprovementSeconds",firstImprovement,"zoomFinalReadySeconds",ready,
                "zoomWorkerIdleFraction",samples==0?-1:idle/(double)samples,
                "zoomBudgetShare",Map.of("current",current,"groups",groups,"branches",branches,
                        "other",requests-current-groups-branches),"finalRequestsByDistance1k2k4k8k16k",distanceBands);
    }
}

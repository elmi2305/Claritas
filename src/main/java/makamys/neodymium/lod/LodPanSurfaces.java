package makamys.neodymium.lod;

import static makamys.neodymium.lod.LodMath.*;

/**
 * A request plan is not a display list. Keep just the addresses that were
 * published before a small change of aim. They have no source priority,
 * no demand, no mesh references and no right to displace native coverage.
 * The render owner must still prove current geometry and a complete,
 * disjoint transfer against the NEW ordinary draw every time.
 */
final class LodPanSurfaces {
    // More than two maximal waves. Prefer the most recent addresses when
    // crossing a long sequence of views; never grow with a player's route.
    private static final int CAP=3584;
    private long[] keys,spare;
    private LodLongSet unique;
    private int size,top;
    private boolean panning;
    private LodHorizonFocus.Aim origin,previous;

    int size(){return panning?size:0;}
    int top(){return top;}
    long key(int i){return keys[i];}
    void clear(){
        if(size>0)unique.clear();
        origin=previous=null;size=top=0;panning=false;
    }

    private static double sq(double x){return x*x;}
    private boolean continuous(LodHorizonFocus.Aim a){
        if(previous==null||origin==null||a.zoom()!=origin.zoom()
                ||Math.abs(a.x()-origin.x())>3||Math.abs(a.z()-origin.z())>3
                ||Math.abs(a.y()-origin.y())>2||Math.abs(a.px()-origin.px())>.05*origin.px()
                ||Math.abs(a.py()-origin.py())>.05*origin.py())return false;
        // A snap to an unrelated direction is a new view. Slow pitch and
        // yaw can cross many narrower predictor thresholds without making
        // the still-visible half of the old surface coarse again.
        return sq(a.fx()-previous.fx())+sq(a.fy()-previous.fy())+sq(a.fz()-previous.fz())
                <=sq(1.5/Math.min(a.px(),a.py()));
    }

    boolean observe(LodHorizonFocus.Aim next){
        if(next==null){clear();return false;}
        boolean keep=continuous(next);
        if(!keep){clear();origin=next;}
        previous=next;
        return keep;
    }

    void capture(LodHorizonFocus.Plan outgoing,LodLongSet drawn,java.util.List<LodTile> visible){
        if(previous==null)return;
        panning=true;
        allocate();
        refill(outgoing,drawn,visible);
    }

    private void allocate(){
        if(keys==null){
            keys=new long[CAP];spare=new long[CAP];unique=new LodLongSet(CAP);
        }
    }

    private void refill(LodHorizonFocus.Plan outgoing,LodLongSet drawn,java.util.List<LodTile> visible){
        unique.clear();
        int n=0;top=0;
        if(outgoing!=null)for(LodTile t:outgoing.work){
            if(!drawn.contains(t.key)||!unique.add(t.key))continue;
            spare[n++]=t.key;
            top=Math.max(top,t.level);
            if(n==CAP)break;
        }
        // The regular tree can finish an L0 while an older plan is
        // outgoing. That first-hit surface may never have been on the
        // current request list. Remember the address only if the last
        // frustum and published draw agree. Never widen source demand.
        // The ordinary publication proof still checks current source,
        // mesh, origin, native ownership and the new full parent mask.
        n=append(spare,n,drawn,visible);
        for(int i=0;i<size&&n<CAP;i++){
            long key=keys[i];
            if(!unique.add(key))continue;
            spare[n++]=key;
            top=Math.max(top,keyLevel(key));
        }
        size=n;
        long[] old=keys;keys=spare;spare=old;
    }

    // A newly framed raw surface can enter and leave the frustum while
    // the request plan is unchanged. Remember its address when visible,
    // not after it leaves. Do not offer any of these addresses to the
    // publisher until an actual continuous change of aim is confirmed.
    void onFrustum(LodLongSet drawn,java.util.List<LodTile> visible){
        if(previous==null||size>=CAP||visible.isEmpty())return;
        allocate();
        size=append(keys,size,drawn,visible);
    }

    private int append(long[] list,int n,LodLongSet drawn,java.util.List<LodTile> visible){
        if(n<CAP)for(LodTile t:visible){
            if(t.level!=0||sq(t.tx*16d+8-previous.x())+sq(t.tz*16d+8-previous.z())<sq(768)
                    ||!drawn.contains(t.key)||!unique.add(t.key))continue;
            list[n++]=t.key;
            if(n==CAP)break;
        }
        return n;
    }
}

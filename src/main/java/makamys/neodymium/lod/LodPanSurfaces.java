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
    private double wheelZoom;
    private LodHorizonFocus.Aim origin,previous;

    int size(){return panning?size:0;}
    int top(){return top;}
    long key(int i){return keys[i];}
    void clear(){
        if(size>0)unique.clear();
        origin=previous=null;size=top=0;panning=false;wheelZoom=0;
    }

    private static double sq(double x){return x*x;}
    private boolean continuous(LodHorizonFocus.Aim a){
        if(previous==null||origin==null
                ||Math.abs(a.x()-origin.x())>3||Math.abs(a.z()-origin.z())>3
                ||Math.abs(a.y()-origin.y())>2)return false;
        // Compare the underlying projection. Wheel stops scale both axes,
        // including during the animation from the previous stop.
        double ratio=a.zoom()/origin.zoom();
        if(Math.abs(a.px()/ratio-origin.px())>.05*origin.px()
                ||Math.abs(a.py()/ratio-origin.py())>.05*origin.py())return false;
        // A snap to an unrelated direction is a new view. Slow pitch and
        // yaw can cross many narrower predictor thresholds without making
        // the still-visible half of the old surface coarse again.
        return sq(a.fx()-previous.fx())+sq(a.fy()-previous.fy())+sq(a.fz()-previous.fz())
                <=sq(1.5/Math.max(Math.min(a.px(),a.py()),Math.min(previous.px(),previous.py())));
    }

    boolean observe(LodHorizonFocus.Aim next){
        if(next==null){clear();return false;}
        boolean keep=continuous(next);
        if(!keep){clear();origin=next;}
        else if(next.zoom()!=previous.zoom()){
            // Keep at most one extra stop, and only for the outgoing footprint.
            wheelZoom=Math.min(previous.zoom(),next.zoom()*2);
        }
        previous=next;
        return keep;
    }

    double wheelZoom(){return wheelZoom;}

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
        if(wheelZoom>0){
            // Include ordinary intermediate levels too. Once the request plan
            // changes, the old list may be the only record of those meshes.
            for(LodTile t:visible){
                if(n==CAP)break;
                if(t.level>=3&&!t.waveEdges)continue; // never transferable by publishSurface
                if(!drawn.contains(t.key)||!unique.add(t.key))continue;
                spare[n++]=t.key;
                top=Math.max(top,t.level);
            }
        }else n=append(spare,n,drawn,visible);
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

package makamys.neodymium.lod;

import gnu.trove.map.hash.TLongIntHashMap;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * Render-owner mailbox for first meshes of real one-block contacts. The
 * wave owns the order (round-robin range bands across the full width).
 * This only remembers that a source event happened. It never snapshots
 * geometry, touches worker-owned state, or gives credit for readiness.
 */
final class LodContactStream {
    private final TLongIntHashMap positions=new TLongIntHashMap();
    private final BitSet pending=new BitSet();
    private int joinCursor;
    private List<LodTile> owners=List.of();

    void reset(LodHorizonFocus.Plan plan){reset(plan,null);}

    void reset(LodHorizonFocus.Plan plan,LodHorizonFocus.Aim belt){
        positions.clear();
        joinCursor=0;
        pending.clear();
        owners=plan==null?List.of():plan.contacts;
        // A belt predicts contacts every 32 blocks, but the completed
        // sources in each packet are only 16 wide. A visible hillside
        // between two proposed rows must not wait for the broad tree
        // scan. Append only intersecting raw packet members, after every
        // direct contact. This does not add any demand or bypass any
        // admission, seam, current-version or draw-list checks.
        if(plan!=null&&belt!=null&&plan.firstReads.size()>owners.size()){
            List<LodTile> strip=new ArrayList<>(plan.firstReads.size());
            strip.addAll(owners);
            // Plan.contacts is a subsequence of work in the same order.
            int cursor=0;
            for(LodTile tile:plan.work)if(tile.level==0){
                if(cursor<owners.size()&&tile==owners.get(cursor))cursor++;
                else if(acrossLens(belt,tile))strip.add(tile);
            }
            owners=strip;
        }
        for(int i=0;i<owners.size();++i){
            LodTile t=owners.get(i);
            positions.put(LodKeyHash.mix(t.key),i+1);
            if(t.isCompleteFor()&&!t.hasMesh())pending.set(i);
        }
    }

    // The 16x16 footprint has a half diagonal of sqrt(128). Round
    // outwards for either oblique edge, including the wave's guard.
    static boolean acrossLens(LodHorizonFocus.Aim a,LodTile tile){
        double x=tile.tx*16d+8-a.x(),z=tile.tz*16d+8-a.z();
        double forward=x*a.fx()+z*a.fz(),side=x*a.rx()+z*a.rz();
        double cosine2=a.fx()*a.fx()+a.fz()*a.fz();
        return forward>0&&cosine2>.64&&a.px()>0
                &&Math.abs(side)<=12+1.07*(forward+12)/(cosine2*a.px());
    }

    void offer(long key){
        int record=positions.get(LodKeyHash.mix(key));
        if(record!=0)pending.set(record-1);
    }

    boolean pending(){return !pending.isEmpty();}

    // A source can arrive exactly once and still need a second mesh:
    // later adjacent samples change the rim before the first swap.
    // Revisit unfinished joins on a rolling cursor, never from the last
    // source event or from the start of a crowded work list. A source
    // edit is *not* such a join; leave it with normal replacement work.
    LodTile join(int checks){
        int size=owners.size();
        for(int n=Math.min(size,checks);n>0;n--){
            LodTile t=owners.get(joinCursor++);
            if(joinCursor==size)joinCursor=0;
            if(!t.meshPending&&t.hasMesh()&&t.meshComplete&&t.meshGood
                    &&t.meshInputVersion!=t.meshedVersion&&t.dataVersion==t.meshedSourceVersion
                    &&t.isCompleteFor()&&!t.covered)return t;
        }
        return null;
    }

    LodTile poll(){
        int i=pending.nextSetBit(0);
        if(i<0)return null;
        pending.clear(i);
        return owners.get(i);
    }
}

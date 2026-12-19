package makamys.neodymium.lod;

/**
 * Spend headroom only while the selected center is missing real samples.
 * A slow frame, cache pressure, or a lost target immediately
 * returns control to the ordinary scheduler. No sleeping or forced FPS cap.
 */
final class LodAimBudget {
    private long previous,blockedUntil;
    private int stable,expensive;
    private boolean active;
    private boolean canDrain;
    // A frame that is healthy again may refill unused worker slots during
    // the boost cooldown. Only under the ordinary caps, at the ordinary
    // refill cadence and with a short downstream queue. No CPU fallback.
    boolean spareRefill(int downstream){return canDrain&&downstream<192;}
    // A ridge support uses 64 sparse inputs. Offer at most one tile's
    // worth and leave half the free worker pool to normal requests.
    // Include in-flight sparse results in the downstream ceiling.
    int bridgeSlots(int downstream,int pending,int limit){
        if(!spareRefill(downstream)||pending<0||pending>=limit)return 0;
        int slots=Math.min(64,Math.min((limit-pending)/2,192-downstream-pending));
        return slots<16?0:slots;
    }
    // During a cold handoff the owner may still have a backlog from
    // overview completion. Each ordinary callback actually delivered in
    // this slice can fund at most one validated bridge arrival. Do not
    // raise the raw lane's total envelope or let credits carry over.
    int turnedOver(int delivered,int outstanding,int sparse,int capacity){
        if(!canDrain||delivered<=0||sparse<0||outstanding>=capacity)return 0;
        return Math.max(0,Math.min(Math.min(delivered,24),Math.min(64-sparse,capacity-outstanding)));
    }
    // A validated sparse probe can use the same empty worker slot as
    // a bridge even while regular seed generation waits for a tick.
    // Never add an extra admission budget to the frame or displace
    // all real support work. Callers also share the attempt cap.
    int surveySlots(int downstream,int free,int available){
        if(!spareRefill(downstream)||available<16||free<8)return 0;
        return Math.min(36,Math.min(free/2,available/3));
    }
    // Limit recoveries by completions, not just noise columns. A
    // validated 2x2 survey needs four per job. One old 128-column
    // transfer could send 128 wide-area jobs but only 32 survey jobs.
    // Keep the same worker admissions and at most one dispatch. Allow
    // an already admitted burst to fill the existing slot by reusing
    // the unoccupied *callback* budget, never after a hitch.
    boolean packSurvey(int downstream,int admitted){
        return !active&&canDrain&&downstream<=64&&admitted>=128;
    }

    long applicationSlice(){
        return active?1_550_000L:canDrain?1_150_000L:600_000L;
    }
    long boostedFrames,brakes;

    void cancel(){
        active=canDrain=false;previous=0;stable=expensive=0;
    }

    boolean frame(long now,boolean demand,boolean pressure){
        long elapsed=previous==0?0:now-previous;
        previous=now;
        if(!demand){cancel();return false;}
        // During cooldown, use otherwise unused time inside the existing
        // work cap to publish finished samples. Never raise queue limits.
        canDrain=!pressure&&elapsed>0&&elapsed<9_000_000L;
        expensive=elapsed>=8_000_000L?expensive+1:0;
        if(pressure || elapsed>=10_000_000L || expensive>=3){
            if(active)++brakes;
            active=false;stable=expensive=0;
            blockedUntil=now+(pressure?75_000_000L:50_000_000L);
            return false;
        }
        if(now<blockedUntil)return false;
        if(elapsed>0&&elapsed<=7_500_000L){
            if(++stable>=3)active=true;
        }else stable=0;
        if(active)++boostedFrames;
        return active;
    }
}

package makamys.neodymium.lod;

import makamys.neodymium.renderer.WorldCurvature;
import static makamys.neodymium.lod.LodMath.*;

/**
 * An address-only transect behind a measured ridge. A source here costs
 * one real L3 chunk, not the 64 needed to seal the surrounding support.
 * Never draw these probes, infer coverage, or synthesize an unknown value.
 * They are only hints to the next ordinary support and raw waves.
 */
final class LodReliefFan {
    // At 64x the projected width of a 128 m support shrinks as
    // the frustum widens. Preserve the 2,304-read limit, but reassign
    // duplicate near lookups to farther sectors before the horizon.
    static final int RAYS=24, LIMIT=2304, ROWS=144;
    private final long[] samples=new long[ROWS*RAYS],requests=new long[LIMIT];
    private final LodLongSet demand=new LodLongSet(LIMIT);
    private final int rows;

    private LodReliefFan(int rows){this.rows=rows;}

    // The render owner constructs this privately in bounded slices.
    // Only an immutable, fully enumerated demand reaches a worker.
    static final class Sweep {
        private final LodReliefFan fan;
        private final LodHorizonFocus.Aim a;
        private final double start;
        private final boolean horizon;
        private final int stride;
        private int row;

        Sweep(LodHorizonFocus.Aim a,double ridge,double radius){
            this.a=a;
            horizon=Math.abs(a.fy())*a.py()<=1.12;
            stride=horizon?112:96;
            start=Math.max(2048,ridge+256);
            double end=Math.min(radius-128,horizon?Math.min(18_000,a.focal()*.92)
                    :Math.min(16_000,a.focal()*.86));
            int rows=(int)Math.max(0,Math.min(horizon?ROWS:96,Math.ceil((end-start)/stride)));
            fan=new LodReliefFan(rows);
        }

        LodReliefFan step(long deadline){
            while(row<fan.rows&&fan.count()<LIMIT){
                double d=start+row*stride;
                int width=horizon?Math.max(12,Math.min(RAYS,2*(int)Math.ceil(d/(64*a.px())))):RAYS;
                // Keep every ray's own known samples for review. Even
                // where the guard already cached a partial surface, no
                // ray is permitted to borrow an adjacent ray's height.
                for(int j=0;j<RAYS;j++){
                    double u=2.04*j/(RAYS-1)-1.02;
                    int cx=(int)Math.floor(a.x()+d*(a.fx()+u*a.rx()/a.px()))>>4;
                    int cz=(int)Math.floor(a.z()+d*(a.fz()+u*a.rz()/a.px()))>>4;
                    if(!LodWorldBounds.insideChunk(cx,cz)||LodWorldBounds.needsClipping(cx<<4,cz<<4,16))continue;
                    fan.samples[row*RAYS+j]=chunkKey(cx,cz);
                }
                // Sample both endpoints first. Stagger interior
                // strata on adjacent rows without changing ray axes.
                for(int j=0;j<width&&fan.count()<LIMIT;j++){
                    int slot=(j&1)==0?j/2:width-1-j/2;
                    int x=(slot*(RAYS-1)+(row*7)%(width-1))/(width-1);
                    long key=fan.samples[row*RAYS+x];
                    int cursor=fan.count();
                    if(key!=0&&fan.demand.add(key))fan.requests[cursor]=key;
                }
                row++;
                if(System.nanoTime()>=deadline)return null;
            }
            return fan;
        }
    }

    int count(){return demand.size();}
    int length(){return count();}
    long address(int i){return requests[i];}
    boolean needs(int cx,int cz){return demand.contains(chunkKey(cx,cz));}

    // A cached or generated center only, not a provisional stride copy or
    // a resampled parent. Return the highest real quadrant in this chunk.
    static int highest(LodTile tile,int cx,int cz){
        if(tile==null)return -1;
        int k=(cx&7)*2+(cz&7)*32,best=-1;
        for(int j=0;j<4;j++){
            int cell=k+(j&1)+(j>>1)*16;
            if((tile.flags[cell]&LodTile.CENTER)==0)return -1;
            if(best<0||tile.height[cell]>tile.height[best])best=cell;
        }
        return best;
    }

    // Walk only a single vertical section at a time. A raised point in
    // this sparse section can nominate a dense support. A miss cannot
    // suppress normal terrain, or authorize an extension of the ridge.
    void review(int column,LodHorizonFocus.Aim a,LodStore store,LodAimWaves waves,
                WorldCurvature.Position point){
        float eye=WorldCurvature.radiusAtEye(a.y()),ground=WorldCurvature.surfaceRadius(eye,a.y());
        double ux=a.ry()*a.fz()-a.rz()*a.fy(),uy=a.rz()*a.fx()-a.rx()*a.fz(),uz=a.rx()*a.fy()-a.ry()*a.fx();
        if(uy<0){ux=-ux;uy=-uy;uz=-uz;}
        double high=-1.04;
        for(int i=0;i<rows;i++){
            long key=samples[i*RAYS+column];
            if(key==0)continue;
            int cx=chunkKeyX(key),cz=chunkKeyZ(key);
            LodTile tile=store.get(3,cx>>3,cz>>3);
            int c=highest(tile,cx,cz);
            if(c<0||tile.height[c]<=0)continue;
            int state=tile.topState[c]&65535;
            double x=(cx<<4)+4+(c&1)*8-a.x(),z=(cz<<4)+4+((c>>4)&1)*8-a.z();
            double h=tile.height[c]+LodColors.surfaceOffset(state)-a.y();
            WorldCurvature.curveRelative(point,x,h,z,eye,ground);
            double depth=a.fx()*point.x+a.fy()*point.y+a.fz()*point.z;
            if(depth<=0)continue;
            double v=(ux*point.x+uy*point.y+uz*point.z)*a.py()/depth;
            if(v<=high)continue;
            double gain=Math.min(v,1.04)-high;
            high=Math.min(v,1.04);
            if(!LodColors.isWaterState(state)&&gain>0)
                waves.witness(column*LodAimWaves.SECTORS/RAYS,cx,cz,Math.hypot(x,z),gain);
            if(high>=1.04)return;
        }
    }
}

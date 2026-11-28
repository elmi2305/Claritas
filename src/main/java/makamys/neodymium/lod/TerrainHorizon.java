package makamys.neodymium.lod;

import java.util.Arrays;

/** Conservative azimuth skyline from fully opaque, authoritative terrain patches. */
final class TerrainHorizon {
    private static final int BINS=2048;
    private static final double SCALE=BINS/(2*Math.PI);
    private static final double CAMERA_TOLERANCE=.25;
    private final double[] slope=new double[BINS],bottom=new double[BINS],depth=new double[BINS];
    private double x,y,z;
    private int occluders;
    private long revision;

    TerrainHorizon(){}
    TerrainHorizon(TerrainHorizon source){
        System.arraycopy(source.slope,0,slope,0,BINS);System.arraycopy(source.bottom,0,bottom,0,BINS);
        System.arraycopy(source.depth,0,depth,0,BINS);x=source.x;y=source.y;z=source.z;occluders=source.occluders;revision=source.revision;
    }

    void reset(double x,double y,double z) {
        ++revision;
        this.x=x;this.y=y;this.z=z;occluders=0;
        Arrays.fill(slope,Double.NEGATIVE_INFINITY);Arrays.fill(bottom,0);Arrays.fill(depth,Double.POSITIVE_INFINITY);
    }

    boolean equivalent(TerrainHorizon other){
        if(occluders==0&&other.occluders==0)return true;
        return x==other.x&&y==other.y&&z==other.z&&occluders==other.occluders
                &&Arrays.equals(slope,other.slope)&&Arrays.equals(bottom,other.bottom)&&Arrays.equals(depth,other.depth);
    }

    boolean matches(double x,double y,double z) {
        return occluders>0&&Math.abs(this.x-x)<=CAMERA_TOLERANCE
                &&Math.abs(this.y-y)<=CAMERA_TOLERANCE&&Math.abs(this.z-z)<=CAMERA_TOLERANCE;
    }

    private double lowAngle,highAngle,near,far;
    private boolean bounds(double x0,double z0,double size) {
        double ax=x0-x,az=z0-z,bx=ax+size,bz=az+size;
        near=Math.hypot(Math.max(0,Math.max(ax,-bx)),Math.max(0,Math.max(az,-bz)));
        if(near<1)return false;
        far=Math.hypot(Math.max(Math.abs(ax),Math.abs(bx)),Math.max(Math.abs(az),Math.abs(bz)));
        double center=Math.atan2(ax+bx,az+bz),lo=Double.POSITIVE_INFINITY,hi=Double.NEGATIVE_INFINITY;
        for(int corner=0;corner<4;++corner) {
            double angle=Math.atan2((corner&1)==0?ax:bx,(corner&2)==0?az:bz)-center;
            // Both atan2 results are in [-pi,pi], so their difference needs at
            // most one wrap. Avoid sin/cos/atan2 for each of four corners.
            if(angle>Math.PI)angle-=2*Math.PI;else if(angle<-Math.PI)angle+=2*Math.PI;
            lo=Math.min(lo,angle);hi=Math.max(hi,angle);
        }
        lowAngle=(center+lo)*SCALE;highAngle=(center+hi)*SCALE;
        return highAngle-lowAngle<BINS/2d;
    }

    void add(double x0,double z0,double size,double minSolidY,double maxSolidY) {
        // Intersect the occluder bounds over every allowed camera translation.
        // A ray through this inner box still meets solid terrain after the eye
        // moves within matches(), including the player's eye-height offset.
        x0+=CAMERA_TOLERANCE;z0+=CAMERA_TOLERANCE;size-=2*CAMERA_TOLERANCE;
        minSolidY+=CAMERA_TOLERANCE;maxSolidY-=CAMERA_TOLERANCE;
        if(size<=0||!bounds(x0,z0,size))return;
        // Use the lower elevation over the entire patch and only bins wholly
        // inside its angular interval. Partial edge bins cannot prove coverage.
        double elevation=(maxSolidY-y)/(maxSolidY>=y?far:near);
        double lower=(minSolidY-y)/(minSolidY<=y?far:near);
        if(lower>=elevation)return;
        int first=(int)Math.ceil(lowAngle+1e-9),last=(int)Math.floor(highAngle-1e-9)-1;
        if(last<first)return;
        ++occluders;
        ++revision;
        for(int bin=first;bin<=last;++bin) {
            int i=Math.floorMod(bin,BINS);
            if(elevation>slope[i]){slope[i]=elevation;bottom[i]=lower;depth[i]=far;}
        }
    }

    long revision(){return revision;}
    int occluders(){return occluders;}

    boolean hidden(double x0,double z0,double size,double minY,double maxY) {
        // Conversely, the target bounds contain every relative position over
        // the same camera tolerance. Uncertain edge rays remain visible.
        x0-=CAMERA_TOLERANCE;z0-=CAMERA_TOLERANCE;size+=2*CAMERA_TOLERANCE;
        minY-=CAMERA_TOLERANCE;maxY+=CAMERA_TOLERANCE;
        if(occluders==0||!bounds(x0,z0,size))return false;
        double elevation=(maxY-y)/(maxY>=y?near:far);
        double lower=(minY-y)/(minY<=y?near:far);
        for(int bin=(int)Math.floor(lowAngle-1e-9);bin<=(int)Math.floor(highAngle+1e-9);++bin) {
            int i=Math.floorMod(bin,BINS);
            if(depth[i]>=near-1 || slope[i]<=elevation+.002 || bottom[i]>=lower-.002)return false;
        }
        return true;
    }
}

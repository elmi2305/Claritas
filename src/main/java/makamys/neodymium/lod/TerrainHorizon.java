package makamys.neodymium.lod;

import java.util.Arrays;
import java.util.BitSet;

/** Conservative azimuth skyline from fully opaque, authoritative terrain patches. */
final class TerrainHorizon {
    static final boolean JOIN_OCCLUDERS = Boolean.getBoolean("neodymium.lod.joinHorizonOccluders");
    private static final int BIN_BITS=11, BINS=1<<BIN_BITS, BIN_MASK=BINS-1;
    private static final int NEEDS_JOINED_PROOF=1<<(2*BIN_BITS);
    private static final double SCALE=BINS/(2*Math.PI);
    private static final double CAMERA_TOLERANCE=.25;
    private static final double MAX_MOTION_MARGIN=.75;
    private final double[] slope=new double[BINS],bottom=new double[BINS],depth=new double[BINS];
    private final double[] joinedTop=JOIN_OCCLUDERS?new double[BINS]:null;
    private final double[] joinedBottom=JOIN_OCCLUDERS?new double[BINS]:null;
    private final double[] joinedDepth=JOIN_OCCLUDERS?new double[BINS]:null;
    private int[] binSources;
    private BitSet availableSources, blockedBins;
    private boolean allJoinedSourcesReady;
    private double x,y,z;
    private double marginX=CAMERA_TOLERANCE, marginZ=CAMERA_TOLERANCE;
    private int occluders;
    private long revision, drawRevision;

    TerrainHorizon(){}
    TerrainHorizon(TerrainHorizon source){
        System.arraycopy(source.slope,0,slope,0,BINS);System.arraycopy(source.bottom,0,bottom,0,BINS);
        System.arraycopy(source.depth,0,depth,0,BINS);x=source.x;y=source.y;z=source.z;occluders=source.occluders;revision=source.revision;
        marginX=source.marginX;
        marginZ=source.marginZ;
        drawRevision=revision;
        if (JOIN_OCCLUDERS) {
            System.arraycopy(source.joinedTop,0,joinedTop,0,BINS);
            System.arraycopy(source.joinedBottom,0,joinedBottom,0,BINS);
            System.arraycopy(source.joinedDepth,0,joinedDepth,0,BINS);
        }
    }

    void reset(double x,double y,double z) {
        reset(x,y,z,0,0);
    }

    void reset(double x,double y,double z,double stepX,double stepZ) {
        ++revision;
        ++drawRevision;
        this.x=x;this.y=y;this.z=z;occluders=0;
        // Teleports and non-finite poses carry no information about the next frame.
        boolean continuous=stepX*stepX+stepZ*stepZ<=16;
        marginX=CAMERA_TOLERANCE+(continuous?Math.min(MAX_MOTION_MARGIN,.75*Math.abs(stepX)):0);
        marginZ=CAMERA_TOLERANCE+(continuous?Math.min(MAX_MOTION_MARGIN,.75*Math.abs(stepZ)):0);
        Arrays.fill(slope,Double.NEGATIVE_INFINITY);Arrays.fill(bottom,0);Arrays.fill(depth,Double.POSITIVE_INFINITY);
        if (binSources != null) {
            Arrays.fill(binSources,0);
            availableSources.clear();
            blockedBins.clear();
            allJoinedSourcesReady=false;
        }
        if (JOIN_OCCLUDERS) {
            Arrays.fill(joinedTop,Double.NEGATIVE_INFINITY);Arrays.fill(joinedBottom,0);Arrays.fill(joinedDepth,Double.POSITIVE_INFINITY);
        }
    }

    boolean equivalent(TerrainHorizon other){
        if(occluders==0&&other.occluders==0)return true;
        return x==other.x&&y==other.y&&z==other.z&&marginX==other.marginX&&marginZ==other.marginZ
                &&occluders==other.occluders
                &&Arrays.equals(slope,other.slope)&&Arrays.equals(bottom,other.bottom)&&Arrays.equals(depth,other.depth)
                &&Arrays.equals(binSources,other.binSources)
                &&(!JOIN_OCCLUDERS||Arrays.equals(joinedTop,other.joinedTop)&&Arrays.equals(joinedBottom,other.joinedBottom)
                &&Arrays.equals(joinedDepth,other.joinedDepth));
    }

    boolean matches(double x,double y,double z) {
        return occluders>0&&Math.abs(this.x-x)<=marginX
                &&Math.abs(this.y-y)<=CAMERA_TOLERANCE&&Math.abs(this.z-z)<=marginZ;
    }

    boolean matchesStationary(double x,double y,double z) {
        return Math.abs(this.x-x)<=CAMERA_TOLERANCE&&Math.abs(this.y-y)<=CAMERA_TOLERANCE
                &&Math.abs(this.z-z)<=CAMERA_TOLERANCE;
    }

    double minEyeX(){return x-marginX;}
    double maxEyeX(){return x+marginX;}
    double minEyeY(){return y-CAMERA_TOLERANCE;}
    double maxEyeY(){return y+CAMERA_TOLERANCE;}
    double minEyeZ(){return z-marginZ;}
    double maxEyeZ(){return z+marginZ;}

    boolean withinNativeFar(double x0,double z0,double size,double low,double top,double radius) {
        double dx=Math.max(x0+size-minEyeX(),maxEyeX()-x0);
        double dy=Math.max(top-minEyeY(),maxEyeY()-low);
        double dz=Math.max(z0+size-minEyeZ(),maxEyeZ()-z0);
        return dx*dx+dy*dy+dz*dz<radius*radius;
    }

    private double lowAngle,highAngle,near,far;
    private boolean bounds(double ax,double az,double bx,double bz) {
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
        add(x0,z0,size,minSolidY,maxSolidY,0);
    }

    void add(double x0,double z0,double size,double minSolidY,double maxSolidY,int source) {
        // Intersect the occluder bounds over every allowed camera translation.
        // A ray through this inner box still meets solid terrain after the eye
        // moves within matches(), including the player's eye-height offset.
        double rx=x0-x,rz=z0-z;
        minSolidY+=CAMERA_TOLERANCE;maxSolidY-=CAMERA_TOLERANCE;
        if(size<=2*Math.max(marginX,marginZ)
                ||!bounds(rx+marginX,rz+marginZ,rx+size-marginX,rz+size-marginZ))return;
        // Use the lower elevation over the entire patch and only bins wholly
        // inside its angular interval. Partial edge bins cannot prove coverage.
        double elevation=(maxSolidY-y)/(maxSolidY>=y?far:near);
        double lower=(minSolidY-y)/(minSolidY<=y?far:near);
        if(lower>=elevation)return;
        int first=(int)Math.ceil(lowAngle+1e-9),last=(int)Math.floor(highAngle-1e-9)-1;
        if(last<first)return;
        ++occluders;
        ++revision;
        ++drawRevision;
        if (source != 0 && binSources == null) {
            binSources=new int[BINS];
            availableSources=new BitSet();
            blockedBins=new BitSet(BINS);
        }
        for(int bin=first;bin<=last;++bin) {
            int i=bin&BIN_MASK;
            if(elevation>slope[i]){
                slope[i]=elevation;bottom[i]=lower;depth[i]=far;
                if (binSources != null) {
                    binSources[i]=source;
                    blockedBins.set(i,source!=0 && !availableSources.get(source));
                }
            }
            if (JOIN_OCCLUDERS) extendInterval(i,lower,elevation,far);
        }
    }

    private void extendInterval(int bin,double lower,double upper,double farthest) {
        if (joinedDepth[bin] == Double.POSITIVE_INFINITY) {
            joinedBottom[bin] = lower;
            joinedTop[bin] = upper;
            joinedDepth[bin] = farthest;
            return;
        }
        // Every input already covers the entire azimuth bin. Join just the elevation
        // intervals that overlap, and require the target to lie behind both sources.
        if (lower + 1e-9 < joinedTop[bin] && upper > joinedBottom[bin] + 1e-9
                && (lower < joinedBottom[bin] || upper > joinedTop[bin])) {
            joinedBottom[bin] = Math.min(joinedBottom[bin],lower);
            joinedTop[bin] = Math.max(joinedTop[bin],upper);
            joinedDepth[bin] = Math.max(joinedDepth[bin],farthest);
        }
    }

    long revision(){return revision;}
    long drawRevision(){return drawRevision;}
    int occluders(){return occluders;}

    void drawSources(BitSet sources) {
        sources.clear();
        if (binSources != null) {
            for (int source : binSources) if (source != 0) sources.set(source);
        }
    }

    void updateDrawSources(BitSet ready,boolean joinedReady) {
        if (binSources == null || allJoinedSourcesReady==joinedReady && availableSources.equals(ready)) return;
        allJoinedSourcesReady=joinedReady;
        availableSources.clear();
        availableSources.or(ready);
        blockedBins.clear();
        for (int bin=0;bin<BINS;++bin) {
            int source=binSources[bin];
            if (source!=0 && !ready.get(source)) blockedBins.set(bin);
        }
        ++drawRevision;
    }

    boolean canDrawCull(int proof) {
        if (proof < 0) return false;
        if (binSources == null) return true;
        if ((proof & NEEDS_JOINED_PROOF)!=0) return allJoinedSourcesReady;
        if (blockedBins.isEmpty()) return true;
        int first=proof&BIN_MASK, end=first+((proof>>>BIN_BITS)&BIN_MASK);
        int blocked=blockedBins.nextSetBit(first);
        if (blocked>=0 && blocked<end) return false;
        if (end<=BINS) return true;
        blocked=blockedBins.nextSetBit(0);
        return blocked<0 || blocked>=end-BINS;
    }

    boolean hidden(double x0,double z0,double size,double minY,double maxY) {
        return proof(x0,z0,size,minY,maxY)>=0;
    }

    /** The geometry proof records the azimuth range that must stay backed by native draws. */
    int proof(double x0,double z0,double size,double minY,double maxY) {
        // Conversely, the target bounds contain every relative position over
        // the same camera tolerance. Uncertain edge rays remain visible.
        double rx=x0-x,rz=z0-z;
        minY-=CAMERA_TOLERANCE;maxY+=CAMERA_TOLERANCE;
        if(occluders==0||!bounds(rx-marginX,rz-marginZ,rx+size+marginX,rz+size+marginZ))return -1;
        double elevation=(maxY-y)/(maxY>=y?near:far);
        double lower=(minY-y)/(minY<=y?near:far);
        double limit=near-1, upper=elevation+.002, base=lower-.002;
        int first=(int)Math.floor(lowAngle-1e-9),last=(int)Math.floor(highAngle+1e-9);
        int flags=0;
        for(int bin=first;bin<=last;++bin) {
            int i=bin&BIN_MASK;
            if (depth[i]<limit && slope[i]>upper && bottom[i]<base) continue;
            if (!JOIN_OCCLUDERS || joinedDepth[i]>=limit || joinedTop[i]<=upper || joinedBottom[i]>=base) return -1;
            flags=NEEDS_JOINED_PROOF;
        }
        return (first&BIN_MASK)|((last-first+1)<<BIN_BITS)|flags;
    }
}

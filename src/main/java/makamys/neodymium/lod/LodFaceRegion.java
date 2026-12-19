package makamys.neodymium.lod;

/** Open camera interval in which every cached face mask is unchanged. */
final class LodFaceRegion {
    private final double[] eye=new double[3],lo=new double[3],hi=new double[3];
    private boolean expanded;
    void reset(double x,double y,double z,boolean expanded){
        eye[0]=x;eye[1]=y;eye[2]=z;
        this.expanded=expanded;
        if(expanded){
            java.util.Arrays.fill(lo,Double.NEGATIVE_INFINITY);
            java.util.Arrays.fill(hi,Double.POSITIVE_INFINITY);
        }
    }
    void include(float[] b,int anchorX,int anchorZ){
        if(b==null)return;
        for(int axis=0;axis<3;++axis){
            double anchor=axis==0?anchorX:axis==2?anchorZ:0;
            float lower=b[axis]-.01f,upper=b[axis+3]+.01f;
            // faceMask casts the camera-relative coordinate to float. Its
            // transition lies at the midpoint of adjacent floats, rather than
            // exactly at the bounds. Open intervals exclude all rounding ties.
            boundary(axis,anchor+((double)Math.nextDown(lower)+lower)*.5);
            boundary(axis,anchor+((double)upper+Math.nextUp(upper))*.5);
        }
    }
    private void boundary(int axis,double value){if(value<eye[axis])lo[axis]=Math.max(lo[axis],value);else hi[axis]=Math.min(hi[axis],value);}
    boolean hasInterval(){return expanded;}
    /** Both proofs admit the current draw pose, including the exact fallback at an open boundary. */
    void intersect(LodFaceRegion other){
        expanded &= other.expanded;
        if(!expanded)return;
        for(int axis=0;axis<3;++axis){
            lo[axis]=Math.max(lo[axis],other.lo[axis]);
            hi[axis]=Math.min(hi[axis],other.hi[axis]);
        }
    }
    boolean samePose(double x,double y,double z){return x==eye[0]&&y==eye[1]&&z==eye[2];}
    boolean contains(double x,double y,double z){
        return samePose(x,y,z)||expanded&&x>lo[0]&&x<hi[0]&&y>lo[1]&&y<hi[1]&&z>lo[2]&&z<hi[2];
    }
}

package makamys.neodymium.lod;

import java.nio.FloatBuffer;
import makamys.neodymium.renderer.WorldCurvature;

/** Projection demand shared by selection and generation; no GL queries in the tick. */
final class LodView {
    static final int TERRAIN_TOP = 320;
    private static final double HALF_TERRAIN_HEIGHT = TERRAIN_TOP * .5;
    private double rx=1,ry,rz,ux,uy=1,uz,fx,fy,fz=1,px=1,py=1;
    private double scale=1,magnification=1;
    private double focalX=378.1168335,focalY=378.1168335,unzoomedFocal;
    private double coneX=1,coneY=1;
    private final double[] coneHorizontal=new double[4],coneVertical=new double[4];
    private double forwardHorizontal,forwardVertical;
    static final String ERROR_BOUND_VERSION="expanded-view-cone-v1";
    private double coneDepthCos,coneDerivative,reliefDerivative;
    private boolean coneBoundValid;
    static final double REFERENCE_FOCAL=378.1168335;
    static final String DEMAND_VERSION="lens-scaled-orientation-v3";
    static final String FOCUS_VERSION="visible-terrain-box-camera-plane-v2";
    private static final double REFERENCE_TURN=Math.acos(.9986);
    private double selectedFx,selectedFy,selectedFz,selectedScale=1;
    private double selectedRx,selectedRy,selectedRz;
    private boolean valid;
    private final WorldCurvature.Bounds bentBounds = new WorldCurvature.Bounds();
    private final WorldCurvature.Position bentCenter = new WorldCurvature.Position();
    private long revision;

    LodView(){}
    LodView(LodView source){
        rx=source.rx;ry=source.ry;rz=source.rz;ux=source.ux;uy=source.uy;uz=source.uz;
        fx=source.fx;fy=source.fy;fz=source.fz;px=source.px;py=source.py;scale=source.scale;magnification=source.magnification;
        focalX=source.focalX;focalY=source.focalY;unzoomedFocal=source.unzoomedFocal;coneX=source.coneX;coneY=source.coneY;
        System.arraycopy(source.coneHorizontal,0,coneHorizontal,0,4);System.arraycopy(source.coneVertical,0,coneVertical,0,4);
        forwardHorizontal=source.forwardHorizontal;forwardVertical=source.forwardVertical;
        coneDepthCos=source.coneDepthCos;coneDerivative=source.coneDerivative;coneBoundValid=source.coneBoundValid;
        reliefDerivative=source.reliefDerivative;
        selectedFx=source.selectedFx;selectedFy=source.selectedFy;selectedFz=source.selectedFz;
        selectedRx=source.selectedRx;selectedRy=source.selectedRy;selectedRz=source.selectedRz;
        selectedScale=source.selectedScale;valid=source.valid;revision=source.revision;
    }

    void update(FloatBuffer view,FloatBuffer projection,int width,int height) {
        update(view,projection,width,height,1);
    }

    void update(FloatBuffer view,FloatBuffer projection,int width,int height,double magnification) {
        double nextScale=Math.max(.25,height*Math.abs(projection.get(5))/756.233667);
        double nx=-view.get(2),ny=-view.get(6),nz=-view.get(10);
        double fLength=Math.sqrt(nx*nx+ny*ny+nz*nz),rightX=view.get(0),rightY=view.get(4),rightZ=view.get(8);
        double rLength=Math.sqrt(rightX*rightX+rightY*rightY+rightZ*rightZ);
        boolean orientationValid=fLength>0&&rLength>0&&Double.isFinite(fLength)&&Double.isFinite(rLength);
        double nfx=orientationValid?nx/fLength:0,nfy=orientationValid?ny/fLength:0,nfz=orientationValid?nz/fLength:0;
        double nrx=orientationValid?rightX/rLength:0,nry=orientationValid?rightY/rLength:0,nrz=orientationValid?rightZ/rLength:0;
        double turnCos=Math.cos(REFERENCE_TURN/Math.max(1,nextScale));
        if(!valid||!orientationValid||selectedFx*nfx+selectedFy*nfy+selectedFz*nfz<turnCos
                ||selectedRx*nrx+selectedRy*nry+selectedRz*nrz<turnCos||Math.abs(Math.log(nextScale/selectedScale))>.025) {
            ++revision;selectedFx=nfx;selectedFy=nfy;selectedFz=nfz;selectedScale=nextScale;
            selectedRx=nrx;selectedRy=nry;selectedRz=nrz;
        }
        rx=view.get(0);ry=view.get(4);rz=view.get(8);
        ux=view.get(1);uy=view.get(5);uz=view.get(9);
        fx=nx;fy=ny;fz=nz;
        px=Math.abs(projection.get(0));py=Math.abs(projection.get(5));
        focalX=width*px*.5;focalY=height*py*.5;
        this.magnification=magnification;
        unzoomedFocal=Math.max(focalX,focalY)/magnification;
        coneX=px/1.25;coneY=py/1.25;
        forwardHorizontal=Math.abs(fx)+Math.abs(fz);forwardVertical=HALF_TERRAIN_HEIGHT*Math.abs(fy);
        for(int plane=0;plane<4;++plane){
            boolean right=plane<2;double signedCone=((plane&1)==0?1:-1)*(right?coneX:coneY);
            coneHorizontal[plane]=Math.abs(signedCone*(right?rx:ux)-fx)+Math.abs(signedCone*(right?rz:uz)-fz);
            coneVertical[plane]=HALF_TERRAIN_HEIGHT*Math.abs(signedCone*(right?ry:uy)-fy);
        }
        updateConeBound();
        scale=nextScale;valid=true;
    }

    private void updateConeBound(){
        double error=Math.max(Math.abs(rx*rx+ry*ry+rz*rz-1),Math.max(Math.abs(ux*ux+uy*uy+uz*uz-1),Math.abs(fx*fx+fy*fy+fz*fz-1)));
        error=Math.max(error,Math.max(Math.abs(rx*ux+ry*uy+rz*uz),Math.max(Math.abs(rx*fx+ry*fy+rz*fz),Math.abs(ux*fx+uy*fy+uz*fz))));
        coneBoundValid=error<1e-5&&px>0&&py>0&&Double.isFinite(px)&&Double.isFinite(py);
        if(!coneBoundValid)return;
        double tx=1.25/px,ty=1.25/py;
        coneDepthCos=1/Math.sqrt(1+tx*tx+ty*ty);
        double ax=focalX*(Math.abs(rx)+tx*Math.abs(fx)),ay=focalY*(Math.abs(ux)+ty*Math.abs(fx));
        double bx=focalX*(Math.abs(rz)+tx*Math.abs(fz)),by=focalY*(Math.abs(uz)+ty*Math.abs(fz));
        coneDerivative=Math.sqrt(Math.max(ax*ax+ay*ay,bx*bx+by*by))*1.001;
        reliefDerivative=Math.hypot(focalX*(Math.abs(ry)+tx*Math.abs(fy)),focalY*(Math.abs(uy)+ty*Math.abs(fy)))*1.001;
    }

    /** Maximum screen displacement between two heights at the same X/Z, if either is in the
     * view cone and both are in the terrain envelope. Applies to distant grazing rays too. */
    double reliefDisplacementBound(double nearestDistance) {
        if (!coneBoundValid || !Double.isFinite(nearestDistance)) return Double.POSITIVE_INFINITY;
        // Use the visible endpoint's projection for the numerator. The other endpoint
        // can move towards the eye by at most the forward component of the height delta.
        double depth = nearestDistance * coneDepthCos - TERRAIN_TOP * Math.abs(fy);
        return depth > 1 ? TERRAIN_TOP * reliefDerivative / depth : Double.POSITIVE_INFINITY;
    }

    boolean valid(){return valid;}
    long revision(){return revision;}
    double scale(){return scale;}
    double magnification(){return magnification;}

    record Facing(double x, double y, double z) {}

    LodHorizonFocus.Aim aim(double x,double y,double z,double zoom){
        if(!coneBoundValid || !hasZoomFacing() || Math.abs(fy)>.8 || !Double.isFinite(unzoomedFocal)
                || unzoomedFocal<=0 || magnification<=0)return null;
        // Actual forward/right basis, not the coarsely quantized selection revision.
        return new LodHorizonFocus.Aim(x,y,z,fx,fy,fz,rx,ry,rz,
                px*zoom/magnification,py*zoom/magnification,unzoomedFocal*zoom,zoom);
    }

    boolean hasZoomFacing() {
        return valid && px > 0 && py > 0 && Double.isFinite(px) && Double.isFinite(py)
                && selectedFx * selectedFx + selectedFy * selectedFy + selectedFz * selectedFz > .5;
    }

    Facing zoomFacing() {
        return new Facing(selectedFx, selectedFy, selectedFz);
    }

    boolean sharesZoomFacing(Facing other) {
        // A turn displaces the old center from the narrow dimension of the lens.
        double tangent = 1 / Math.max(px, py);
        double threshold = 1 / Math.sqrt(1 + tangent * tangent);
        return selectedFx * other.x + selectedFy * other.y + selectedFz * other.z >= threshold;
    }

    /** Nominal cell size for already displayed terrain. Optical zoom changes requested
     * detail while the camera's physical approach still limits retained coarse geometry. */
    double retainedCellPixels(int level,double distance){
        return (valid?unzoomedFocal:REFERENCE_FOCAL)*(1<<level)/Math.max(1,distance);
    }

    /** Upper bound for the existing expanded-cone estimate at any orientation. */
    double turnCellPixels(int level,double distance){
        if(!coneBoundValid)return 0; // An unqualified projection cannot start turn preparation.
        double tx=1/coneX,ty=1/coneY;
        // Each horizontal axis contributes at most sqrt(1+tan^2) to a
        // projected component. The cone cosine bounds the minimum depth.
        double derivative=Math.sqrt(focalX*focalX*(1+tx*tx)+focalY*focalY*(1+ty*ty));
        return 1.001*derivative*(1<<level)/(Math.max(1,distance)*coneDepthCos);
    }

    double focusDistance(double dx,double dz,double size,double cameraY,double height) {
        if(!valid)return 0; // Initial projection uncertainty must not starve nearby work.
        if(!visible(dx,dz,size,cameraY))return Double.POSITIVE_INFINITY;
        center(dx,dz,size,cameraY,height);
        double x=bentCenter.x,y=bentCenter.y,z=bentCenter.z,depth=fx*x+fy*y+fz*z;
        // A visible tile can cross the camera plane with its centre behind the
        // eye. Its visible wedge still needs data; centre depth is not visibility.
        if(depth<=1e-6)return 0;
        double u=px*(rx*x+ry*y+rz*z)/depth,v=py*(ux*x+uy*y+uz*z)/depth;
        double radius=Math.max(px,py)*size*.707107/depth;
        return Math.max(0,Math.sqrt(u*u+v*v)-radius);
    }

    // Diagnostic ray intersection with the sea-level plane. Sky samples stay empty.
    boolean groundSample(double u,double v,double cameraY,double[] point){
        double dy=fy+ry*u/px+uy*v/py;
        if(!valid||dy>=-1e-8||cameraY<=64)return false;
        double distance=(64-cameraY)/dy;
        point[0]=(fx+rx*u/px+ux*v/py)*distance;
        point[1]=(fz+rz*u/px+uz*v/py)*distance;
        return true;
    }

    int horizontalBand(double dx, double dz, double size, double cameraY, double height, int bands) {
        center(dx,dz,size,cameraY,height);
        double x=bentCenter.x,y=bentCenter.y,z=bentCenter.z;
        double depth = fx * x + fy * y + fz * z;
        if (!valid || !(depth > 0)) return bands / 2;
        double viewportX = .5 + .5 * px * (rx * x + ry * y + rz * z) / depth;
        return Math.max(0, Math.min(bands - 1, (int)(viewportX * bands)));
    }

    /** Projected X/Z cell-edge estimate over the tile's world-height envelope.
     * Euclidean distance alone under-refines the edges of an overhead view. */
    double horizontalPixelsPerBlock(double dx,double dz,double size,double cameraY,double distance) {
        if(!valid)return REFERENCE_FOCAL/Math.max(1,distance);
        float eyeRadius = WorldCurvature.radiusAtEye(cameraY);
        if (eyeRadius > 0) {
            float groundRadius = WorldCurvature.surfaceRadius(eyeRadius,cameraY);
            bentBounds.set(dx,-cameraY,dz,dx+size,TERRAIN_TOP-cameraY,dz+size,eyeRadius,groundRadius);
            double nearest=Math.hypot(Math.hypot(Math.max(0,Math.max(bentBounds.minX,-bentBounds.maxX)),
                    Math.max(0,Math.max(bentBounds.minY,-bentBounds.maxY))),
                    Math.max(0,Math.max(bentBounds.minZ,-bentBounds.maxZ)));
            double projectionBound=coneBoundValid?coneDerivative/coneDepthCos:Math.max(focalX,focalY)*4;
            return projectionBound*Math.max(1,(eyeRadius+TERRAIN_TOP-cameraY)/groundRadius)/Math.max(1,nearest);
        }
        double maximum=0,minimumDepth=Math.max(1,distance*.1);
        for(int corner=0;corner<8;++corner) {
            double x=dx+((corner&1)==0?0:size),y=((corner&2)==0?0:TERRAIN_TOP)-cameraY,z=dz+((corner&4)==0?0:size);
            double inverseDepth=1/Math.max(minimumDepth,fx*x+fy*y+fz*z);
            double vx=rx*x+ry*y+rz*z,vy=ux*x+uy*y+uz*z;
            double ax=focalX*(rx-vx*fx*inverseDepth)*inverseDepth,ay=focalY*(ux-vy*fx*inverseDepth)*inverseDepth;
            double bx=focalX*(rz-vx*fz*inverseDepth)*inverseDepth,by=focalY*(uz-vy*fz*inverseDepth)*inverseDepth;
            maximum=Math.max(maximum,Math.max(ax*ax+ay*ay,bx*bx+by*by));
        }
        double result=Math.sqrt(maximum);
        if(!coneBoundValid)return result;
        double x=Math.max(0,Math.max(dx,-dx-size)),z=Math.max(0,Math.max(dz,-dz-size));
        double y=Math.max(0,Math.max(-cameraY,cameraY-TERRAIN_TOP)),nearest=Math.sqrt(x*x+y*y+z*z);
        // Within the expanded view cone, depth >= Euclidean distance * its
        // corner cosine. Projected derivatives are bounded by the cone edges.
        // Corners outside it must not inflate detail for the visible fragment.
        return nearest>0?Math.min(result,coneDerivative/(nearest*coneDepthCos)):result;
    }

    /** Exact projected vertical span of the world-height box while all corners are in front.
     * A linear-fractional coordinate on a positive-depth box has extrema at its corners. */
    double verticalSpanPixels(double dx,double dz,double size,double cameraY){
        if(!valid)return Double.POSITIVE_INFINITY;
        double low=Double.POSITIVE_INFINITY,high=Double.NEGATIVE_INFINITY;
        for(int corner=0;corner<8;++corner){
            double x=dx+((corner&1)==0?0:size),y=((corner&2)==0?0:TERRAIN_TOP)-cameraY,z=dz+((corner&4)==0?0:size);
            double depth=fx*x+fy*y+fz*z;
            if(depth<=0||!Double.isFinite(depth))return Double.POSITIVE_INFINITY;
            double pixel=focalY*(ux*x+uy*y+uz*z)/depth;
            if(!Double.isFinite(pixel))return Double.POSITIVE_INFINITY;
            low=Math.min(low,pixel);high=Math.max(high,pixel);
        }
        return high-low;
    }

    /** Approximate viewport area of published parent geometry, for work order only. */
    double refinementArea(double dx,double dz,double size,double cameraY,double lowY,double highY) {
        if(!valid)return 0;
        float radius=WorldCurvature.radiusAtEye(cameraY);
        if(radius>0) bentBounds.set(dx,lowY-cameraY,dz,dx+size,highY-cameraY,dz+size,
                radius,WorldCurvature.surfaceRadius(radius,cameraY));
        double left=1,right=-1,bottom=1,top=-1;
        for(int corner=0;corner<8;++corner){
            double x=dx+((corner&1)==0?0:size),y=((corner&2)==0?lowY:highY)-cameraY,z=dz+((corner&4)==0?0:size);
            if(radius>0){
                x=(corner&1)==0?bentBounds.minX:bentBounds.maxX;
                y=(corner&2)==0?bentBounds.minY:bentBounds.maxY;
                z=(corner&4)==0?bentBounds.minZ:bentBounds.maxZ;
            }
            double depth=fx*x+fy*y+fz*z;
            if(!(depth>0))return 0;
            double u=px*(rx*x+ry*y+rz*z)/depth,v=py*(ux*x+uy*y+uz*z)/depth;
            left=Math.min(left,u);right=Math.max(right,u);
            bottom=Math.min(bottom,v);top=Math.max(top,v);
        }
        return Math.max(0,Math.min(1,right)-Math.max(-1,left))*Math.max(0,Math.min(1,top)-Math.max(-1,bottom));
    }

    /** The actual [0,320] terrain box plus the existing 25% turn/prefetch margin.
     * A huge sphere extends far above the world and falsely focuses whole distant
     * regions, especially at intermediate heights. Plane supports are precomputed. */
    boolean visible(double dx,double dz,double size,double cameraY) {
        if(!valid)return true;
        float eyeRadius=WorldCurvature.radiusAtEye(cameraY);
        if(eyeRadius>0){
            bentBounds.set(dx,-1-cameraY,dz,dx+size,TERRAIN_TOP+1-cameraY,dz+size,
                    eyeRadius,WorldCurvature.surfaceRadius(eyeRadius,cameraY));
            return curvedPlanePasses(fx,fy,fz)
                    && curvedPlanePasses(fx-coneX*rx,fy-coneX*ry,fz-coneX*rz)
                    && curvedPlanePasses(fx+coneX*rx,fy+coneX*ry,fz+coneX*rz)
                    && curvedPlanePasses(fx-coneY*ux,fy-coneY*uy,fz-coneY*uz)
                    && curvedPlanePasses(fx+coneY*ux,fy+coneY*uy,fz+coneY*uz);
        }
        double x=dx+size*.5,y=HALF_TERRAIN_HEIGHT-cameraY,z=dz+size*.5;
        double half=size*.5,depth=fx*x+fy*y+fz*z,margin=1e-9*(Math.abs(depth)+half+HALF_TERRAIN_HEIGHT);
        if(depth+forwardHorizontal*half+forwardVertical < -margin)return false;
        double right=(rx*x+ry*y+rz*z)*coneX;
        if(right-depth>coneHorizontal[0]*half+coneVertical[0]+margin
                ||-right-depth>coneHorizontal[1]*half+coneVertical[1]+margin)return false;
        double up=(ux*x+uy*y+uz*z)*coneY;
        return up-depth<=coneHorizontal[2]*half+coneVertical[2]+margin
                &&-up-depth<=coneHorizontal[3]*half+coneVertical[3]+margin;
    }

    private void center(double dx,double dz,double size,double cameraY,double height){
        float radius=WorldCurvature.radiusAtEye(cameraY);
        WorldCurvature.curveRelative(bentCenter,dx+size*.5,height-cameraY,dz+size*.5,radius,
                WorldCurvature.surfaceRadius(radius,cameraY));
    }

    private boolean curvedPlanePasses(double x,double y,double z){
        return x*(x>=0?bentBounds.maxX:bentBounds.minX)
                +y*(y>=0?bentBounds.maxY:bentBounds.minY)
                +z*(z>=0?bentBounds.maxZ:bentBounds.minZ) >= 0;
    }
}

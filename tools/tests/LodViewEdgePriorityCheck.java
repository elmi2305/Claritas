package makamys.neodymium.lod;

import java.nio.FloatBuffer;
import java.util.Random;
import makamys.neodymium.config.Config;
import makamys.neodymium.renderer.WorldCurvature;

/** Visible interior witnesses must receive finite work priority even with an off-screen tile centre. */
public class LodViewEdgePriorityCheck {
    static LodView view(double[] r,double[] u,double[] f,float px,float py){
        FloatBuffer v=FloatBuffer.allocate(16),p=FloatBuffer.allocate(16);v.put(15,1);
        for(int i=0;i<3;++i){v.put(i*4,(float)r[i]);v.put(i*4+1,(float)u[i]);v.put(i*4+2,(float)-f[i]);}
        p.put(0,px);p.put(5,py);LodView result=new LodView();result.update(v,p,1920,1080);return result;
    }
    static double dot(double[] a,double x,double y,double z){return a[0]*x+a[1]*y+a[2]*z;}

    private static void checkReliefBound() {
        Random random = new Random(0x556f6c64);
        int sampled = 0;
        for (double pitch : new double[]{0, 30, 60, 90}) {
            double sin = Math.sin(Math.toRadians(pitch)), cos = Math.cos(Math.toRadians(pitch));
            double[] f = {0,-sin,-cos}, r = {1,0,0}, u = {0,cos,-sin};
            for (float zoom : new float[]{1, 4, 256}) {
                float px=.64f*zoom, py=1.14f*zoom;
                LodView lens = view(r,u,f,px,py);
                for (int i=0; i<1000; ++i) {
                    // Place one height along a ray in the expanded viewport, with the other
                    // height free to be off-screen. Cover grazing and overhead rays alike.
                    double depth = 500 + random.nextDouble()*50_000_000;
                    double ax = (2*random.nextDouble()-1)*1.25/px, ay = (2*random.nextDouble()-1)*1.25/py;
                    double x=depth*ax, y=depth*(f[1]+ay*u[1]), z=depth*(f[2]+ay*u[2]);
                    double delta = random.nextBoolean() ? -320 : 320;
                    double displacedDepth = depth+f[1]*delta;
                    double sx = 960*px*(x/displacedDepth-ax);
                    double sy = 540*py*((dot(u,x,y+delta,z))/displacedDepth-ay);
                    double nearestY = Math.max(0, Math.max(Math.min(y,y+delta), -Math.max(y,y+delta)));
                    double nearestDistance = Math.sqrt(x*x+z*z+nearestY*nearestY);
                    double bound = lens.reliefDisplacementBound(nearestDistance);
                    if (Math.hypot(sx,sy)>bound) throw new AssertionError("Relief projection exceeded the safe bound");
                    ++sampled;
                }
            }
        }
        if (!Double.isInfinite(new LodView().reliefDisplacementBound(20_000_000)))
            throw new AssertionError("An unknown camera qualified for reduced detail");
        System.out.println("PASS: projected relief bound encloses " + sampled + " height displacements across pitch and zoom");
    }

    private static void checkCurvedZoom(double eye,double distance,int span,int strength,float zoom) {
        Config.worldCurvature=true;
        Config.worldCurvatureStrength=strength;
        float radius=WorldCurvature.radiusAtEye(eye);
        WorldCurvature.Position target=new WorldCurvature.Position();
        WorldCurvature.curveRelative(target,0,64-eye,-distance,radius,WorldCurvature.surfaceRadius(radius,eye));
        double norm=Math.hypot(target.y,target.z);
        double y=target.y/norm,z=target.z/norm;
        LodView lens=view(new double[]{1,0,0},new double[]{0,-z,y},new double[]{0,y,z},.64f*zoom,1.14f*zoom);
        double x0=-span*.5,z0=-distance-span*.5;
        if(!lens.visible(x0,z0,span,eye)||!Double.isFinite(lens.focusDistance(x0,z0,span,eye,64)))
            throw new AssertionError("Terrain on the curved zoom axis was culled or lost work priority");
        Config.worldCurvature=false;
        // A short height box models the uploaded surface, independent of the
        // wider [0,320] demand envelope used to keep possible detail visible.
        if(lens.refinementArea(x0,z0,span,eye,63,65)!=0)
            throw new AssertionError("Curved zoom witness also fit the flat uploaded surface");
    }

    public static void main(String[] args){
        LodView plain=view(new double[]{1,0,0},new double[]{0,1,0},new double[]{0,0,-1},.8f,1.42f);
        if(!plain.visible(-512,-16,512,175)||!Double.isFinite(plain.focusDistance(-512,-16,512,175,128)))
            throw new AssertionError("Visible left wedge was deferred because its centre lies behind the eye");
        if(Double.isFinite(plain.focusDistance(0,1000,64,175,128)))throw new AssertionError("Completely hidden box gained visible priority");
        if(!Double.isFinite(new LodView().focusDistance(0,0,512,175,128)))throw new AssertionError("Initial projection starved work");
        double thin=plain.refinementArea(0,-1000,64,175,72,73);
        double tall=plain.refinementArea(0,-1000,64,175,72,110);
        if(!(thin>0&&tall>thin&&tall<=4)
                ||plain.refinementArea(3000,-1000,64,175,72,110)!=0
                ||plain.refinementArea(0,1000,64,175,72,110)!=0)
            throw new AssertionError("Viewport area rewarded work outside the image or discarded a thin visible surface");
        Random random=new Random(0x656467652d766965L);long witnesses=0,crossing=0;
        for(int camera=0;camera<100;++camera){
            double yaw=random.nextDouble()*Math.PI*2,pitch=(random.nextDouble()-.5)*2.2;
            double[] f={Math.sin(yaw)*Math.cos(pitch),-Math.sin(pitch),-Math.cos(yaw)*Math.cos(pitch)};
            double[] r={Math.cos(yaw),0,Math.sin(yaw)},u={-Math.sin(yaw)*Math.sin(pitch),-Math.cos(pitch),Math.cos(yaw)*Math.sin(pitch)};
            // Either handedness is valid for this witness oracle; it uses the same explicit basis.
            float px=(float)(.5+random.nextDouble()*1.5),py=(float)(.7+random.nextDouble()*2);
            LodView lens=view(r,u,f,px,py);double eyeY=random.nextDouble()*2200-200;
            for(int sample=0;sample<3000;++sample){
                double x=random.nextDouble()*20000-10000,z=random.nextDouble()*20000-10000,y=random.nextDouble()*320;
                double depth=dot(f,x,y-eyeY,z);if(depth<=1||Math.abs(px*dot(r,x,y-eyeY,z)/depth)>1||Math.abs(py*dot(u,x,y-eyeY,z)/depth)>1)continue;
                int span=16<<random.nextInt(14);double dx=Math.floor(x/span)*span,dz=Math.floor(z/span)*span;
                if(!lens.visible(dx,dz,span,eyeY))throw new AssertionError("Actual viewport witness rejected by prefetch visibility");
                double focus=lens.focusDistance(dx,dz,span,eyeY,128);
                if(!Double.isFinite(focus)||!Double.isFinite(LodLoadingPriority.priority(Math.hypot(x,z),focus,true)))throw new AssertionError("Visible interior witness starved");
                ++witnesses;if(dot(f,dx+span*.5,128-eyeY,dz+span*.5)<=0)++crossing;
            }
        }
        if(witnesses<10000||crossing<10)throw new AssertionError("Insufficient edge/camera-plane coverage");
        System.out.println("PASS: "+witnesses+" viewport witnesses retain finite work priority, including "+crossing+" tiles with centres behind the eye; fully hidden tiles remain deferred");
        checkReliefBound();
        checkCurvedZoom(30_000_000,20_000_000,32768,100,32);
        checkCurvedZoom(90,3900,16,400,256);
        System.out.println("PASS: curved narrow-lens witnesses at orbital and local render distances");
    }
}

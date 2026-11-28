package makamys.neodymium.lod;

import java.nio.FloatBuffer;
import java.util.Random;

/** Visible interior witnesses must receive finite work priority even with an off-screen tile centre. */
public class LodViewEdgePriorityCheck {
    static LodView view(double[] r,double[] u,double[] f,float px,float py){
        FloatBuffer v=FloatBuffer.allocate(16),p=FloatBuffer.allocate(16);v.put(15,1);
        for(int i=0;i<3;++i){v.put(i*4,(float)r[i]);v.put(i*4+1,(float)u[i]);v.put(i*4+2,(float)-f[i]);}
        p.put(0,px);p.put(5,py);LodView result=new LodView();result.update(v,p,1920,1080);return result;
    }
    static double dot(double[] a,double x,double y,double z){return a[0]*x+a[1]*y+a[2]*z;}
    public static void main(String[] args){
        LodView plain=view(new double[]{1,0,0},new double[]{0,1,0},new double[]{0,0,-1},.8f,1.42f);
        if(!plain.visible(-512,-16,512,175)||!Double.isFinite(plain.focusDistance(-512,-16,512,175,128)))
            throw new AssertionError("Visible left wedge was deferred because its centre lies behind the eye");
        if(Double.isFinite(plain.focusDistance(0,1000,64,175,128)))throw new AssertionError("Completely hidden box gained visible priority");
        if(!Double.isFinite(new LodView().focusDistance(0,0,512,175,128)))throw new AssertionError("Initial projection starved work");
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
    }
}

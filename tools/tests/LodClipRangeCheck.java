package makamys.neodymium.lod;
import java.util.*;

/** Compare the bound with both requested GLU planes and the exact encoded clipping plane. */
public class LodClipRangeCheck {
    static int checks;
    static long depth24(double distance,float near,float far){
        return Math.round((far/(far-(double)near))*(1-near/distance)*0xffffff);
    }
    static void check(float near,float far){
        float delta=far-near,a=-(far+near)/delta,b=-2f*near*far/delta;
        float bound=LodClipRange.farLowerBound(a,b);
        double encoded=a<-1f?(double)b/((double)a+1d):Double.POSITIVE_INFINITY;
        if(!(bound>0)||bound>far||bound>encoded)throw new AssertionError("Unsafe clip bound near="+near+" far="+far+" encoded="+encoded+" bound="+bound);
        ++checks;
    }
    public static void main(String[] args){
        Random random=new Random(0x636c697072616e67L);
        for(int i=0;i<1000000;++i){float near=(float)Math.pow(10,-3+random.nextDouble()*7),far=(float)(near*(1.001+Math.pow(10,random.nextDouble()*12)));check(near,far);}
        for(int radius:new int[]{512,16384,65536,131072,262144}){
            float near=.05f,far=radius*2f;check(near,far);
            float a=-(far+near)/(far-near),b=-2f*near*far/(far-near),bound=LodClipRange.farLowerBound(a,b);
            if(bound<radius*.15f)throw new AssertionError("Huge-view bound unnecessarily disables nearby occluders");
            System.out.println("radius="+radius+" farLowerBound="+bound);
        }
        check(.05f,Float.MAX_VALUE/4);
        if(LodClipRange.farLowerBound(Float.NaN,-1)!=Float.MAX_VALUE||LodClipRange.farLowerBound(-.5f,-1)!=Float.MAX_VALUE)
            throw new AssertionError("Invalid perspective accepted");
        for(int y:new int[]{8192,32768,131072})for(float fov:new float[]{.35f,4,70,110})for(float aspect:new float[]{.5f,16f/9,8}){
            float far=y*2f,near=LodClipRange.nearForDistantWorld(.05f,far,fov,aspect,y-320);
            double corner=Math.hypot(1,Math.tan(Math.toRadians(fov)/2)*Math.hypot(1,aspect));
            if(!(near>.05f&&near<far&&(double)near*corner<y-320))throw new AssertionError("Satellite near plane can clip visible terrain");
            if(depth24(y-63,near,far)-depth24(y-64,near,far)<4)
                throw new AssertionError("Satellite projection did not distinguish adjacent native block heights");
            check(near,far);
        }
        if(LodClipRange.nearForDistantWorld(.05f,16384,70,16f/9,4)!=.05f)
            throw new AssertionError("Close geometry changed the near plane");
        System.out.println("PASS: "+checks+" float projections stay inside requested and encoded far planes, including rounded-infinite huge views");
        System.out.println("PASS: overhead near planes preserve the frustum envelope and separate adjacent heights in 24-bit depth");
    }
}

package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.nio.FloatBuffer;
import java.util.*;
/** Validate the actual projected bound against visible point derivatives and the previous corner estimate. */
public class LodProjectionConeCheck {
    static double get(LodView view,String name)throws Exception{Field f=LodView.class.getDeclaredField(name);f.setAccessible(true);return f.getDouble(view);}
    static LodView camera(double yaw,double pitch,double zoom)throws Exception{
        yaw=Math.toRadians(yaw);pitch=Math.toRadians(pitch);
        double fx=-Math.sin(yaw)*Math.cos(pitch),fy=-Math.sin(pitch),fz=Math.cos(yaw)*Math.cos(pitch);
        double rx=Math.cos(yaw),rz=Math.sin(yaw),ux=-Math.sin(yaw)*Math.sin(pitch),uy=Math.cos(pitch),uz=Math.cos(yaw)*Math.sin(pitch);
        FloatBuffer m=FloatBuffer.allocate(16),p=FloatBuffer.allocate(16);m.put(0,(float)rx);m.put(4,0);m.put(8,(float)rz);
        m.put(1,(float)ux);m.put(5,(float)uy);m.put(9,(float)uz);m.put(2,(float)-fx);m.put(6,(float)-fy);m.put(10,(float)-fz);m.put(15,1);
        p.put(0,(float)(zoom/(Math.tan(Math.toRadians(35))*1920/1080)));p.put(5,(float)(zoom/Math.tan(Math.toRadians(35))));
        LodView view=new LodView();view.update(m,p,1920,1080);return view;
    }
    static double bound(LodView view,double dx,double dz,double size,double cameraY)throws Exception{
        double x=Math.max(0,Math.max(dx,-dx-size)),z=Math.max(0,Math.max(dz,-dz-size)),y=Math.max(0,Math.max(-cameraY,cameraY-320));
        double distance=Math.sqrt(x*x+y*y+z*z);if(distance==0)return Double.POSITIVE_INFINITY;
        double tx=1.25/get(view,"px"),ty=1.25/get(view,"py"),depth=distance/Math.sqrt(1+tx*tx+ty*ty);
        double ax=get(view,"focalX")*(Math.abs(get(view,"rx"))+tx*Math.abs(get(view,"fx")));
        double ay=get(view,"focalY")*(Math.abs(get(view,"ux"))+ty*Math.abs(get(view,"fx")));
        double bx=get(view,"focalX")*(Math.abs(get(view,"rz"))+tx*Math.abs(get(view,"fz")));
        double by=get(view,"focalY")*(Math.abs(get(view,"uz"))+ty*Math.abs(get(view,"fz")));
        return Math.sqrt(Math.max(ax*ax+ay*ay,bx*bx+by*by))/depth*1.00001;
    }
    static double legacy(LodView view,double dx,double dz,double size,double cameraY,double distance)throws Exception{
        double maximum=0,minDepth=Math.max(1,distance*.1);
        for(int c=0;c<8;c++){
            double x=dx+((c&1)==0?0:size),y=((c&2)==0?0:320)-cameraY,z=dz+((c&4)==0?0:size);
            double inverse=1/Math.max(minDepth,get(view,"fx")*x+get(view,"fy")*y+get(view,"fz")*z);
            double vx=get(view,"rx")*x+get(view,"ry")*y+get(view,"rz")*z,vy=get(view,"ux")*x+get(view,"uy")*y+get(view,"uz")*z;
            double ax=get(view,"focalX")*(get(view,"rx")-vx*get(view,"fx")*inverse)*inverse,ay=get(view,"focalY")*(get(view,"ux")-vy*get(view,"fx")*inverse)*inverse;
            double bx=get(view,"focalX")*(get(view,"rz")-vx*get(view,"fz")*inverse)*inverse,by=get(view,"focalY")*(get(view,"uz")-vy*get(view,"fz")*inverse)*inverse;
            maximum=Math.max(maximum,Math.max(ax*ax+ay*ay,bx*bx+by*by));
        }
        return Math.sqrt(maximum);
    }
    public static void main(String[] args)throws Exception{
        Random random=new Random(8160919);long checked=0,visible=0,reduced=0,legacyUnderestimates=0;double largest=1,legacyUnderRatio=1;
        for(double height:new double[]{68.62,320,16384,65536,131072})for(double pitch:new double[]{4,30,60,89})for(double zoom:new double[]{1,4,64}){
            LodView view=camera(-128.659808,pitch,zoom);
            for(int i=0;i<3000;i++){
                double size=16<<random.nextInt(14),dx=(random.nextDouble()*524288-262144),dz=(random.nextDouble()*524288-262144);
                double edgeX=Math.max(0,Math.max(dx,-dx-size)),edgeZ=Math.max(0,Math.max(dz,-dz-size));
                double range=Math.sqrt(edgeX*edgeX+edgeZ*edgeZ+Math.pow(Math.max(0,height-256),2));
                double old=legacy(view,dx,dz,size,height,range),candidate=view.horizontalPixelsPerBlock(dx,dz,size,height,range);
                if(candidate>old*(1+1e-10))throw new AssertionError("Tighter bound increased detail demand");
                if(view.visible(dx,dz,size,height)){++visible;if(candidate<old){++reduced;largest=Math.max(largest,old/candidate);}}
                for(int point=0;point<4;point++){
                    double x=dx+size*random.nextDouble(),z=dz+size*random.nextDouble(),y=320*random.nextDouble()-height;
                    double d=get(view,"fx")*x+get(view,"fy")*y+get(view,"fz")*z;if(d<=0)continue;
                    double vx=get(view,"rx")*x+get(view,"ry")*y+get(view,"rz")*z,vy=get(view,"ux")*x+get(view,"uy")*y+get(view,"uz")*z;
                    if(Math.abs(get(view,"px")*vx/d)>1.25||Math.abs(get(view,"py")*vy/d)>1.25)continue;
                    double ax=get(view,"focalX")*(get(view,"rx")-vx*get(view,"fx")/d)/d,ay=get(view,"focalY")*(get(view,"ux")-vy*get(view,"fx")/d)/d;
                    double bx=get(view,"focalX")*(get(view,"rz")-vx*get(view,"fz")/d)/d,by=get(view,"focalY")*(get(view,"uz")-vy*get(view,"fz")/d)/d;
                    double actual=Math.sqrt(Math.max(ax*ax+ay*ay,bx*bx+by*by)),cone=bound(view,dx,dz,size,height);
                    double nearest=Math.hypot(Math.hypot(edgeX,edgeZ),Math.max(0,Math.max(-height,height-320)));
                    if(nearest>=1&&cone>view.turnCellPixels(0,nearest))throw new AssertionError("Turn preparation underbounded an expanded-cone cell");
                    if(actual>cone*(1+1e-6))throw new AssertionError("Visible derivative exceeded independent expanded-cone bound");
                    if(candidate<old*(1-1e-10)&&actual>candidate*(1+1e-6))throw new AssertionError("Clipped estimate introduced undersampling");
                    if(actual>old*(1+1e-6)){++legacyUnderestimates;legacyUnderRatio=Math.max(legacyUnderRatio,actual/old);}
                    ++checked;
                }
            }
        }
        LodView fallback=camera(30,40,16);FloatBuffer malformed=FloatBuffer.allocate(16),projection=FloatBuffer.allocate(16);
        for(int i=0;i<16;i++)malformed.put(i,i%5==0?2:0);projection.put(0,2);projection.put(5,2);fallback.update(malformed,projection,1920,1080);
        double original=legacy(fallback,100,-10000,512,65536,60000);
        if(fallback.horizontalPixelsPerBlock(100,-10000,512,65536,60000)!=original)throw new AssertionError("Non-orthonormal view did not retain conservative fallback");
        if(checked<50000||reduced==0||largest<10)throw new AssertionError("Projection cases did not exercise visible derivatives and inflated off-screen corners");
        System.out.println("PASS: visible derivative checks="+checked+"; view-overlapping tiles="+visible+"; reduced bounds="+reduced+"; largest old/bound ratio="+largest+"; no introduced undersampling; non-orthonormal fallback preserved; existing corner-estimate undercounts="+legacyUnderestimates+" (largest ratio "+legacyUnderRatio+")");
    }
}

package makamys.neodymium.lod;

import java.util.Random;

/** Independent segment/solid-box oracle for conservative skyline rejection.
 * Compile alongside TerrainHorizon.java; no game or GL dependencies required.
 */
public class HorizonRayCheck {
    private static boolean blocked(double x,double y,double z,double tx,double ty,double tz,
                                   double bx,double bz,double size,double bottom,double top){
        double near=0,far=1;
        double[] eye={x,y,z},delta={tx-x,ty-y,tz-z},lo={bx,bottom,bz},hi={bx+size,top,bz+size};
        for(int axis=0;axis<3;++axis){
            if(Math.abs(delta[axis])<1e-12){if(eye[axis]<lo[axis]||eye[axis]>hi[axis])return false;continue;}
            double a=(lo[axis]-eye[axis])/delta[axis],b=(hi[axis]-eye[axis])/delta[axis];
            near=Math.max(near,Math.min(a,b));far=Math.min(far,Math.max(a,b));
            if(near>far)return false;
        }
        return near<1&&far>0;
    }
    public static void main(String[] args){
        Random random=new Random(0x434c415249544153L);int hidden=0;long checked=0;
        for(int scene=0;scene<4000;++scene){
            double size=16+random.nextInt(113),bx=random.nextDouble()*300-150;
            double bz=40+random.nextDouble()*300,low=random.nextDouble()*30,high=80+random.nextDouble()*100;
            if((scene&1)!=0)bz=-bz-size;
            TerrainHorizon horizon=new TerrainHorizon();horizon.reset(0,64,0);horizon.add(bx,bz,size,low,high);
            double ratio=3+random.nextDouble()*40,targetSize=4+random.nextDouble()*128;
            double tx=(bx+size*.5)*ratio-targetSize*.5,tz=(bz+size*.5)*ratio-targetSize*.5;
            double targetLow=35+random.nextDouble()*80,targetHigh=targetLow+random.nextDouble()*150;
            if(!horizon.hidden(tx,tz,targetSize,targetLow,targetHigh))continue;
            ++hidden;
            for(int cx=-1;cx<=1;++cx)for(int cy=-1;cy<=1;++cy)for(int cz=-1;cz<=1;++cz){
                if(!horizon.matches(cx*.25,64+cy*.25,cz*.25))throw new AssertionError("camera envelope mismatch");
                for(int px=0;px<3;++px)for(int py=0;py<3;++py)for(int pz=0;pz<3;++pz){
                    if(!blocked(cx*.25,64+cy*.25,cz*.25,tx+px*targetSize*.5,
                            targetLow+py*(targetHigh-targetLow)*.5,tz+pz*targetSize*.5,bx,bz,size,low,high))
                        throw new AssertionError("Visible ray rejected in scene "+scene);
                    ++checked;
                }
            }
        }
        if(hidden<1000)throw new AssertionError("Insufficient hidden targets: "+hidden);
        System.out.println("PASS: "+hidden+" hidden boxes, "+checked+" independently checked rays across camera tolerance");
        checkPatchUnion(random);
    }
    private static void checkPatchUnion(Random random){
        long rays=0;int hidden=0;
        for(int scene=0;scene<200;++scene){
            java.util.List<double[]> boxes=new java.util.ArrayList<>();TerrainHorizon horizon=new TerrainHorizon();horizon.reset(0,64,0);
            for(int x=0;x<8;++x)for(int z=0;z<8;++z)if(random.nextInt(5)!=0){
                double[] box={x*4-16,z*4+16,4,40+random.nextInt(16),80+random.nextInt(80)};boxes.add(box);
                horizon.add(box[0],box[1],box[2],box[3],box[4]);
            }
            for(int target=0;target<20;++target){
                double size=4+random.nextInt(128),tx=random.nextDouble()*1600-800,tz=500+random.nextDouble()*4000;
                double low=random.nextDouble()*60,high=80+random.nextDouble()*180;
                if(!horizon.hidden(tx,tz,size,low,high))continue;++hidden;
                for(int cx=-1;cx<=1;++cx)for(int cy=-1;cy<=1;++cy)for(int cz=-1;cz<=1;++cz)
                    for(int corner=0;corner<8;++corner){
                        double x=tx+((corner&1)==0?0:size),y=(corner&2)==0?low:high,z=tz+((corner&4)==0?0:size);
                        boolean hit=false;for(double[] box:boxes)if(blocked(cx*.25,64+cy*.25,cz*.25,x,y,z,box[0],box[1],box[2],box[3],box[4])){hit=true;break;}
                        if(!hit)throw new AssertionError("Visible ray rejected by patch union");++rays;
                    }
            }
        }
        if(hidden<1000)throw new AssertionError("Insufficient patch-union hidden targets");
        System.out.println("PASS: "+hidden+" multi-patch hidden boxes, "+rays+" independently intersected union rays");
    }
}

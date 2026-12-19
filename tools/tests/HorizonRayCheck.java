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
        checkMotionEnvelope(random);
        checkWrappedSourceRange();
        if (TerrainHorizon.JOIN_OCCLUDERS) checkVerticalUnion();
        checkPatchUnion(random);
    }

    private static void checkMotionEnvelope(Random random) {
        TerrainHorizon moving=new TerrainHorizon(), stationary=new TerrainHorizon();
        int proved=0, stationaryProved=0;
        long rays=0;
        for (int scene=0;scene<4000;++scene) {
            double x=(scene&1)==0?29_999_000:-29_999_000, y=68, z=(scene&2)==0?0:-29_999_000;
            double stepX=random.nextDouble()*2-1,stepZ=random.nextDouble()*2-1;
            double bx=x+random.nextDouble()*40-20,bz=z+((scene&4)==0?1:-1)*(20+random.nextDouble()*75);
            double size=4,bottom=60,top=110+random.nextDouble()*40;
            double ratio=6+random.nextDouble()*30,targetSize=4+random.nextDouble()*40;
            double tx=x+(bx-x+size/2)*ratio-targetSize/2,tz=z+(bz-z+size/2)*ratio-targetSize/2;
            double low=30+random.nextDouble()*80,high=low+random.nextDouble()*180;
            moving.reset(x,y,z,stepX,stepZ);moving.add(bx,bz,size,bottom,top);
            stationary.reset(x,y,z);stationary.add(bx,bz,size,bottom,top);
            if (stationary.hidden(tx,tz,targetSize,low,high)) ++stationaryProved;
            if (!moving.hidden(tx,tz,targetSize,low,high)) continue;
            ++proved;
            for (int eye=0;eye<8;++eye) {
                double ex=(eye&1)==0?moving.minEyeX():moving.maxEyeX();
                double ey=(eye&2)==0?moving.minEyeY():moving.maxEyeY();
                double ez=(eye&4)==0?moving.minEyeZ():moving.maxEyeZ();
                for (int corner=0;corner<8;++corner) {
                    double px=tx+((corner&1)==0?0:targetSize),py=(corner&2)==0?low:high;
                    double pz=tz+((corner&4)==0?0:targetSize);
                    if (!blocked(ex,ey,ez,px,py,pz,bx,bz,size,bottom,top))
                        throw new AssertionError("Moving skyline hid a visible corner at scene "+scene);
                    ++rays;
                }
            }
        }
        if (proved<1000 || proved>=stationaryProved) throw new AssertionError("Invalid moving proof yield: "+proved);
        moving.reset(15.5,68,-15.5,1,-1);moving.add(0,20,40,0,120);
        TerrainHorizon copy=new TerrainHorizon(moving);
        if (!copy.equivalent(moving) || !copy.matches(16.5,68.25,-16.5)
                || copy.matchesStationary(16.5,68.25,-16.5) || copy.matches(16.50001,68.25,-16.5)
                || copy.matches(16.5,68.25001,-16.5) || copy.matches(16.5,68.25,-16.50001))
            throw new AssertionError("Moving proof did not preserve exact copy or camera bounds");
        moving.reset(0,68,0,1,0);stationary.reset(0,68,0);
        if (moving.withinNativeFar(10,0,4,67,69,15.5) || !stationary.withinNativeFar(10,0,4,67,69,15.5))
            throw new AssertionError("Native clipping did not account for camera translation");
        moving.reset(0,68,0,5,5);
        if (moving.maxEyeX()!=.25 || moving.minEyeZ()!=-.25) throw new AssertionError("Teleport expanded the proof");
        moving.reset(0,68,0,Double.NaN,1);
        if (moving.maxEyeX()!=.25 || moving.minEyeZ()!=-.25) throw new AssertionError("Invalid motion expanded the proof");
        System.out.println("PASS: "+proved+" moving proofs of "+stationaryProved+" stationary proofs, "+rays+" independent corner rays");
    }

    private static void checkWrappedSourceRange() {
        TerrainHorizon skyline=new TerrainHorizon();
        skyline.reset(0,64,0);
        skyline.add(-20,30,40,0,140,1);
        skyline.add(1,40,12,0,220,2);
        int both=skyline.proof(-4,200,16,48,90);
        int left=skyline.proof(-40,200,8,48,90);
        if (both<0 || left<0) throw new AssertionError("Wrapped source proof fixture is visible");
        java.util.BitSet sources=new java.util.BitSet();
        skyline.drawSources(sources);
        if (sources.cardinality()!=2 || skyline.canDrawCull(both)) throw new AssertionError("Unvalidated azimuth range could cull");
        skyline.updateDrawSources(sources,true);
        if (!skyline.canDrawCull(both)) throw new AssertionError("Wrapped range with both sources failed to cull");
        sources.clear(2);skyline.updateDrawSources(sources,false);
        if (skyline.canDrawCull(both) || !skyline.canDrawCull(left))
            throw new AssertionError("Wrapped source range failed to isolate the interrupted side");
    }

    private static void checkVerticalUnion() {
        TerrainHorizon skyline = new TerrainHorizon();
        skyline.reset(0,64,0);
        skyline.add(-32,32,64,0,88);
        if (skyline.hidden(-8,200,16,30,137)) throw new AssertionError("Low ridge covered the high part of the target");
        skyline.reset(0,64,0);
        skyline.add(-32,32,64,61,150,1);
        if (skyline.hidden(-8,200,16,30,137)) throw new AssertionError("Upper ridge covered a ray below its base");
        skyline.add(-32,32,64,0,88,2);
        if (!skyline.hidden(-8,200,16,30,137)) throw new AssertionError("Overlapping ridges did not form a connected proof");
        java.util.BitSet valid=new java.util.BitSet();valid.set(1,3);
        int combined=skyline.proof(-8,200,16,30,137);
        skyline.updateDrawSources(valid,true);
        if (!skyline.canDrawCull(combined)) throw new AssertionError("Joined proof failed with both native sources ready");
        valid.clear(2);skyline.updateDrawSources(valid,false);
        if (skyline.canDrawCull(combined)) throw new AssertionError("Joined proof survived the loss of one contributing source");
        TerrainHorizon copy = new TerrainHorizon(skyline);
        if (!copy.hidden(-8,200,16,30,137))
            throw new AssertionError("Selection snapshot lost the combined proof");
        for (int cx=-1;cx<=1;++cx) for (int cy=-1;cy<=1;++cy) for (int cz=-1;cz<=1;++cz) {
            double x=cx*.25, y=64+cy*.25, z=cz*.25;
            for (int a=0;a<=4;++a) for (int b=0;b<=20;++b) for (int c=0;c<=4;++c) {
                double tx=-8+a*4, ty=30+b*107d/20, tz=200+c*4;
                if (!blocked(x,y,z,tx,ty,tz,-32,32,64,0,88) && !blocked(x,y,z,tx,ty,tz,-32,32,64,61,150))
                    throw new AssertionError("Combined proof rejected a visible ray under camera motion");
            }
        }
        skyline.reset(0,64,0);
        skyline.add(-32,32,64,0,88);
        skyline.add(-32,32,64,100,180);
        if (skyline.hidden(-8,200,16,30,137)) throw new AssertionError("Occlusion crossed a vertical gap");
        skyline.reset(0,64,0);
        skyline.add(-32,32,64,0,88);
        skyline.add(-32,256,64,40,200);
        if (skyline.hidden(-8,200,16,30,137)) throw new AssertionError("A farther ridge contributed to a nearer target's proof");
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

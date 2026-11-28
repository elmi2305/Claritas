package makamys.neodymium.lod;
import java.util.*;

/** Region reuse must preserve the actual float-rounded face masks, including rebased meshes. */
public class LodFaceRegionCheck {
    record Box(float[] b,int x,int z){}
    static int mask(Box box,double x,double y,double z){
        float[] b=box.b;if(b==null)return 127;
        float fx=(float)(x-box.x),fy=(float)y,fz=(float)(z-box.z);int mask=127;
        if(fy<b[1]-.01f)mask&=~1;if(fy>b[4]+.01f)mask&=~32;
        if(fx>b[3]+.01f)mask&=~2;if(fx<b[0]-.01f)mask&=~4;
        if(fz>b[5]+.01f)mask&=~8;if(fz<b[2]-.01f)mask&=~16;return mask;
    }
    public static void main(String[] args){
        Random random=new Random(0x6661636572656769L);long checked=0,accepted=0;
        for(int scene=0;scene<2000;++scene){
            double x=(random.nextInt(129)-64)*8192.+random.nextDouble()*32,y=random.nextDouble()*300,z=(random.nextInt(129)-64)*8192.+random.nextDouble()*32;
            List<Box> boxes=new ArrayList<>();LodFaceRegion region=new LodFaceRegion();region.reset(x,y,z,true);
            for(int i=0;i<30;++i){int ax=(random.nextInt(129)-64)*8192,az=(random.nextInt(129)-64)*8192;
                float bx=(float)(x-ax+random.nextGaussian()*16),bz=(float)(z-az+random.nextGaussian()*16),by=(float)(y+random.nextGaussian()*16);
                float[] b=i%17==0?null:new float[]{bx,by,bz,bx+.125f+random.nextInt(32),by+.125f+random.nextInt(32),bz+.125f+random.nextInt(32)};
                boxes.add(new Box(b,ax,az));region.include(b,ax,az);
            }
            for(int i=0;i<300;++i){double px=x+random.nextGaussian(),py=y+random.nextGaussian(),pz=z+random.nextGaussian();
                if(!region.contains(px,py,pz))continue;++accepted;
                for(Box box:boxes){if(mask(box,x,y,z)!=mask(box,px,py,pz))throw new AssertionError("Changed face mask inside cached region");++checked;}
            }
        }
        if(accepted<10000)throw new AssertionError("Insufficient accepted probes");
        LodFaceRegion stationary=new LodFaceRegion();stationary.reset(24,65,32,true);
        stationary.reset(24,65,32,false);
        if(!stationary.contains(24,65,32)||stationary.contains(24.001,65,32))
            throw new AssertionError("A stationary rebuild reused the preceding movement interval");
        System.out.println("PASS: "+checked+" face masks unchanged across "+accepted+" accepted cameras and mixed mesh origins");
    }
}

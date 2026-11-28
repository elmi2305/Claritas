package makamys.neodymium.lod;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Random;
import makamys.neodymium.util.FrustumHelper;
import org.lwjgl.util.vector.Matrix4f;

/** Check visibility against the original six-plane test through view and mesh mutations. */
public class LodFrustumCacheCheck {
    static final class Probe extends FrustumHelper {
        int calls; boolean result=true; double[] bounds;
        @Override public int classifyAABB(double a,double b,double c,double d,double e,double f,float margin){return 0;}
        @Override public boolean testAABB(double a,double b,double c,double d,double e,double f){
            ++calls; bounds=new double[]{a,b,c,d,e,f}; return result;
        }
    }
    static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    static FloatBuffer identity(){FloatBuffer b=FloatBuffer.allocate(16);for(int i=0;i<16;i++)b.put(i,i%5==0?1:0);return b;}
    public static void main(String[] args){
        FloatBuffer mv=identity(),proj=identity(); mv.position(7);proj.position(9);
        Probe probe=new Probe();LodFrustumCache cache=new LodFrustumCache(probe);
        LodTile tile=new LodTile(2,-10,20);tile.meshMinY=13;tile.meshMaxY=91;
        require(cache.update(mv,proj,1,2,3,.5f),"Initial view ignored");
        require(cache.visible(tile),"Initial result lost");
        require(Arrays.equals(probe.bounds,new double[]{-641,11,1277,-577,89.5,1341}),"Draw bounds changed");
        for(int i=0;i<10000;i++){
            require(!cache.update(mv,proj,1,2,3,.5f),"Unchanged view invalidated");
            probe.result=false;require(cache.visible(tile),"Cached result changed");
        }
        require(probe.calls==1&&cache.hits==10000,"Repeated plane tests");
        require(mv.position()==7&&proj.position()==9,"Buffer position changed");
        for(FloatBuffer b:new FloatBuffer[]{mv,proj})for(int i=0;i<16;i++){
            b.put(i,b.get(i)+.125f);probe.result=!probe.result;int previous=probe.calls;
            require(cache.update(mv,proj,1,2,3,.5f),"Matrix component ignored: "+i);
            require(cache.visible(tile)==probe.result&&probe.calls==previous+1,"Stale matrix result");
        }
        double[][] poses={{2,2,3,.5},{2,3,3,.5},{2,3,4,.5},{2,3,4,.75}};
        for(double[] p:poses){int previous=probe.calls;
            require(cache.update(mv,proj,p[0],p[1],p[2],(float)p[3]),"Pose or native offset ignored");
            cache.visible(tile);require(probe.calls==previous+1,"Pose reused old test");
        }
        tile.publishMeshBounds(0,0,-17,200,null);++tile.gpuLayoutRevision;
        int previous=probe.calls;cache.visible(tile);
        require(probe.calls==previous+1&&probe.bounds[1]==-20&&probe.bounds[4]==197.75,"Uploaded bounds ignored");
        Probe otherProbe=new Probe();LodFrustumCache other=new LodFrustumCache(otherProbe);
        other.update(mv,proj,2,3,4,.75f);other.visible(tile);
        require(otherProbe.calls==1,"Independent view owner reused visibility");
        cache.visible(tile);require(probe.calls==previous+2,"Returning owner reused another cache");

        FrustumHelper oracle=new FrustumHelper(),actual=new FrustumHelper();
        cache=new LodFrustumCache(actual);Random random=new Random(0xC1A817A5L);
        for(int view=0;view<100;view++){
            for(int i=0;i<16;i++){mv.put(i,random.nextFloat()*2-1);proj.put(i,random.nextFloat()*2-1);}
            double x=random.nextDouble()*524288-262144,y=random.nextDouble()*131072,z=random.nextDouble()*524288-262144;
            float offset=random.nextFloat();cache.update(mv,proj,x,y,z,offset);
            Matrix4f m=new Matrix4f(),p=new Matrix4f(),combined=new Matrix4f();
            mv.position(0);proj.position(0);m.load(mv);p.load(proj);Matrix4f.mul(p,m,combined);
            oracle.extractPlanes(combined);actual.extractPlanes(combined);
            for(int i=0;i<1000;i++){
                LodTile t=new LodTile(random.nextInt(15),random.nextInt(1024)-512,random.nextInt(1024)-512);
                t.meshMinY=random.nextInt(320);t.meshMaxY=t.meshMinY+random.nextInt(321);
                int size=LodMath.tileSizeBlocks(t.level);double tx=t.tx*(double)size-x,tz=t.tz*(double)size-z;
                boolean expected=oracle.testAABB(tx,t.meshMinY-y,tz,tx+size,t.meshMaxY-y+offset,tz+size);
                require(cache.visible(t)==expected&&cache.visible(t)==expected,"Oracle visibility mismatch");
            }
        }
        // Many fine chunks share one containing 256-block region. The fast
        // classification must exactly match individual tests at every height.
        long checks=0;
        for(double y:new double[]{175,1000,2000,4000,8000,65536})for(int turn=0;turn<12;++turn){
            Matrix4f m=new Matrix4f();m.rotate((float)(turn*Math.PI/6),new org.lwjgl.util.vector.Vector3f(0,1,0));
            Matrix4f p=new Matrix4f();p.m00=.8f;p.m11=1.4f;p.m22=-1.00001f;p.m23=-1;p.m32=-.2f;p.m33=0;
            Matrix4f combined=Matrix4f.mul(p,m,null);oracle.extractPlanes(combined);actual.extractPlanes(combined);
            mv.clear();proj.clear();m.store(mv);p.store(proj);cache.update(mv,proj,240.5,y,328.5,.12f);
            for(int z=-32;z<64;++z)for(int x=-32;x<64;++x){
                LodTile t=new LodTile(0,x,z);t.meshMinY=0;t.meshMaxY=100;
                double tx=x*16d-240.5,tz=z*16d-328.5;
                boolean expected=oracle.testAABB(tx,-y,tz,tx+16,100-y+.12f,tz+16);
                require(cache.visible(t)==expected,"Containing region changed fine visibility");++checks;
            }
        }
        require(!LodFrustumCache.REGIONS||cache.regionAccepts+cache.regionRejects>100000,"Containing regions did not bypass fine tests");
        System.out.println("PASS: exact matrix/pose/upload invalidation; 100000 random and "+checks+" altitude/turn oracle comparisons; region bypasses="+(cache.regionAccepts+cache.regionRejects));
    }
}

package makamys.neodymium.lod;

import java.nio.FloatBuffer;
import java.util.*;

/** A pending selection must retain its own projection, skyline and hysteresis snapshot. */
public class LodSelectionSnapshotCheck {
    public static void main(String[] args){
        FloatBuffer matrix=FloatBuffer.allocate(16),projection=FloatBuffer.allocate(16);
        for(int i=0;i<16;++i)matrix.put(i,i%5==0?1:0);
        projection.put(0,2);projection.put(5,2);projection.put(10,-1.01f);projection.put(11,-1);projection.put(14,-16);
        LodView original=new LodView();original.update(matrix,projection,1920,1080);LodView copy=new LodView(original);
        Random random=new Random(0x736e617073686f74L);double[][] cases=new double[5000][6];
        for(double[] c:cases){
            c[0]=random.nextDouble()*800-400;c[1]=-random.nextDouble()*2000-200;c[2]=16<<random.nextInt(6);c[3]=1000;
            c[4]=copy.horizontalPixelsPerBlock(c[0],c[1],c[2],c[3],1000);c[5]=copy.focusDistance(c[0],c[1],c[2],c[3],128);
        }
        projection.put(0,.1f);projection.put(5,.1f);matrix.put(0,-1);original.update(matrix,projection,854,480);
        for(double[] c:cases)if(Double.compare(c[4],copy.horizontalPixelsPerBlock(c[0],c[1],c[2],c[3],1000))!=0
                ||Double.compare(c[5],copy.focusDistance(c[0],c[1],c[2],c[3],128))!=0)throw new AssertionError("Projection alias");
        if(copy.revision()==original.revision())throw new AssertionError("View revision alias");
        TerrainHorizon skyline=new TerrainHorizon();skyline.reset(0,0,0);skyline.add(-20,30,40,-8,20);
        if(!skyline.hidden(0,200,16,0,5))throw new AssertionError("Invalid skyline fixture");
        TerrainHorizon saved=new TerrainHorizon(skyline);skyline.reset(500,500,500);
        if(!saved.matches(0,0,0)||!saved.hidden(0,200,16,0,5)||skyline.matches(0,0,0))throw new AssertionError("Skyline alias");
        LodLongSet keys=new LodLongSet();for(int i=0;i<1000;++i)keys.add(LodMath.tileKey(i%15,i-500,-i));
        LodLongSet savedKeys=new LodLongSet(keys);keys.clear();
        if(savedKeys.size()!=1000)throw new AssertionError("Hysteresis alias");
        System.out.println("PASS: 5000 projection demands, skyline arrays and 1000 raw hysteresis keys remain independent");
    }
}

package makamys.neodymium.lod;

import java.util.*;
import net.minecraft.src.*;

/** Compare snapshot reuse with the real Voronoi biome graph for every point alignment. */
public class LodBiomePointCheck {
    public static void main(String[] args)throws Exception{
        LodMeshHeightSnapshotCheck.initializeBlocks();Random random=new Random(0x51096e8);int checked=0;
        for(WorldType type:new WorldType[]{WorldType.DEFAULT,WorldType.LARGE_BIOMES,WorldType.DEFAULT_1_1})
            for(long seed:new long[]{0,-173592,Long.MIN_VALUE,Long.MAX_VALUE}){
                WorldChunkManager manager=new WorldChunkManager(seed,type);LodBiomePoint point=new LodBiomePoint(seed);
                BiomeGenBase[] window=null,actual=null;
                for(int test=0;test<4000;++test){
                    int x=test<32?(test-16):random.nextInt(60000001)-30000000,z=random.nextInt(60000001)-30000000;
                    int gx=x>>2,gz=z>>2;window=manager.getBiomesForGeneration(window,gx-2,gz-2,6,6);
                    BiomeGenBase expected=point.at(window,6,gx-2,gz-2,x,z);
                    actual=manager.getBiomeGenAt(actual,x,z,1,1,false);
                    if(expected!=actual[0])throw new AssertionError(seed+" "+type+" "+x+","+z+" expected="+actual[0].biomeID+" actual="+expected.biomeID);
                    ++checked;
                }
            }
        System.out.println("PASS biome point snapshot: "+checked+" exact queries, 4 seeds, 3 world types, all alignments and +/-30M coordinates");
    }
}

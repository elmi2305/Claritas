package makamys.neodymium.lod;

import java.util.*;

/** Cached query equivalence and invalidation against the uncached geometric oracle. */
public class HorizonCacheCheck {
    public static void main(String[] args){
        Random random=new Random(0x6361636865726179L);TerrainHorizon a=new TerrainHorizon(),b=new TerrainHorizon();
        a.reset(0,64,0);a.add(-16,32,32,48,110);b.reset(0,64,0);b.add(300,300,16,48,150);
        TerrainHorizon rebuilt=new TerrainHorizon();rebuilt.reset(0,64,0);rebuilt.add(-16,32,32,48,110);
        if(!a.equivalent(rebuilt))throw new AssertionError("Identical rebuilt proof differs");
        rebuilt.reset(0,64,0);if(a.equivalent(rebuilt))throw new AssertionError("Removed proof compares equal");
        rebuilt.add(-16,32,32,48,110);rebuilt.add(-4,8,8,48,120);
        if(a.equivalent(rebuilt))throw new AssertionError("New proof compares equal");
        int checked=0;
        for(int i=0;i<20000;++i){
            LodTile tile=new LodTile(random.nextInt(5),random.nextInt(33)-16,random.nextInt(33)+1);
            tile.meshMinY=32+random.nextInt(40);tile.meshMaxY=tile.meshMinY+random.nextInt(100);tile.gpuLayoutRevision=1;
            int size=LodMath.tileSizeBlocks(tile.level);
            for(TerrainHorizon horizon:new TerrainHorizon[]{a,b,a}){
                boolean expected=horizon.hidden(tile.tx*(double)size,tile.tz*(double)size,size,tile.meshMinY-2,tile.meshMaxY+2);
                if(tile.hiddenByHorizon(horizon)!=expected||!tile.horizonQueryValid(horizon)||tile.hiddenByHorizon(horizon)!=expected)throw new AssertionError("Owner/query mismatch");
                ++checked;
            }
            ++tile.gpuLayoutRevision;
            if(!tile.horizonQueryValid(a))throw new AssertionError("Unchanged bounds invalidated by layout");
            tile.publishMeshBounds(0,0,tile.meshMinY,tile.meshMaxY+100,null);
            if(tile.horizonQueryValid(a))throw new AssertionError("Mesh revision not invalidated");
            if(tile.hiddenByHorizon(a)!=a.hidden(tile.tx*(double)size,tile.tz*(double)size,size,tile.meshMinY-2,tile.meshMaxY+2))throw new AssertionError("Changed bounds mismatch");
            tile.publishMeshBounds(512,-512,tile.meshMinY,tile.meshMaxY,new float[]{-300,20,600,-280,60,620});++tile.gpuLayoutRevision;
            if(tile.hiddenByHorizon(a)!=a.hidden(211,87,22,18,62))throw new AssertionError("Anchored mesh bounds mismatch");
            a.reset(0,64,0);if(tile.horizonQueryValid(a))throw new AssertionError("Proof reset not invalidated");
            a.add(-16,32,32,48,110);
        }
        System.out.println("PASS: "+checked+" cached queries match raw geometry; owner, proof, mesh and rebase invalidation checked");
    }
}

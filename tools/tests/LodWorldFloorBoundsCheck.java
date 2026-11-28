package makamys.neodymium.lod;

import java.nio.*;

/** Unknown neighbors must not extrude terrain thousands of blocks beneath the world's floor. */
public class LodWorldFloorBoundsCheck {
    public static void main(String[] args)throws Exception{
        LodMeshHeightSnapshotCheck.initializeBlocks();int cases=0;
        for(int level:new int[]{0,1,4,8,12})for(int id:new int[]{1,9}){
            LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);LodTile tile=store.getOrCreate(level,-1,1,0);
            for(int i=0;i<256;++i){tile.setCell(i,96,0xff556677,0xff443322,id<<4,1<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));tile.setGround(i,96,0);}
            LodMesher.Result result=new LodMesher().build(new LodMesher.Input(store,tile,LodMesher.captureHeights(store,tile),0,0,true,false));
            if(result.minY<0)throw new AssertionError("Below-world skirt at level "+level+": "+result.minY);
            ByteBuffer data=ByteBuffer.wrap(result.data).order(ByteOrder.LITTLE_ENDIAN);
            for(int v=0;v<result.vertexCount;++v){float y=data.getFloat(v*24+4);if(y<0||y>97)throw new AssertionError("Invalid terrain vertex height "+y);}
            ++cases;
        }
        System.out.println("PASS: "+cases+" solid/water meshes from one-block to 4096-block cells stay within physical world bounds, including missing neighbors");
    }
}

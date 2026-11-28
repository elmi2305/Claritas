package makamys.neodymium.lod;

import java.nio.*;
import java.util.Arrays;

/** Inspect real mesh vertices: bed material belongs at physical bed depth, not at water height. */
public class LodWaterFloorMeshCheck {
    public static void main(String[] args)throws Exception{
        LodMeshHeightSnapshotCheck.initializeBlocks();
        LodStore store=new LodStore(r->r.state=LodStore.REGION_LOADED,false);LodTile t=store.getOrCreate(0,0,0,0);
        for(int i=0;i<256;++i){t.setCell(i,63,0xff3355aa,0x44334455,9<<4,1<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));t.setGround(i,48,0);}
        int[][] empty=new int[256][];Arrays.fill(empty,new int[0]);t.vegetation=new LodVegetation(empty,new short[256],new byte[256]);
        LodMesher mesher=new LodMesher();LodMesher.Result mesh=mesher.build(new LodMesher.Input(store,t,LodMesher.captureHeights(store,t),0,0,true,false));
        ByteBuffer data=ByteBuffer.wrap(mesh.data).order(ByteOrder.LITTLE_ENDIAN);int floor=0,water=0;
        for(int v=0;v<mesh.vertexCount;++v){int at=v*24,info=data.getInt(at+20);float y=data.getFloat(at+4);
            if((info&(1<<18))==0&&(info&(1<<21))!=0){
                if(y!=48||(info&65535)!=16||(info&(1<<19))==0)throw new AssertionError("Wrong floor position/material/light flag");++floor;
            }else if((info&(1<<18))!=0&&((info>>16)&3)==0){if(Math.abs(y-(63-1f/9f))>.0001)throw new AssertionError("Water surface moved");++water;}
        }
        if(floor!=4||water!=4)throw new AssertionError("Uniform bed and water should each merge to one quad");
        if(mesh.waterSurfaceVertices!=4||mesh.faceCounts[0]!=8||(data.getInt(20)&(1<<18))==0)
            throw new AssertionError("The indexed mesh must start with the water quad and keep the bed in the opaque range");
        mesh=mesher.build(new LodMesher.Input(store,t,LodMesher.captureHeights(store,t),0,0,false,false));
        data=ByteBuffer.wrap(mesh.data).order(ByteOrder.LITTLE_ENDIAN);
        if(mesh.waterSurfaceVertices!=6||mesh.faceCounts!=null||(data.getInt(20)&(1<<18))==0)
            throw new AssertionError("The triangle mesh must start with the water surface");
        t.vegetation=null;mesh=mesher.build(new LodMesher.Input(store,t,LodMesher.captureHeights(store,t),0,0,true,false));
        data=ByteBuffer.wrap(mesh.data).order(ByteOrder.LITTLE_ENDIAN);
        floor=0;
        for(int v=0;v<mesh.vertexCount;++v){int at=v*24,info=data.getInt(at+20);
            if((info&(1<<18))==0&&(info&(1<<21))!=0){if(data.getFloat(at+4)!=48)throw new AssertionError("Generated bed rose to water level");++floor;}}
        if(floor!=4)throw new AssertionError("Native water rays lose their bed beyond client vegetation data");
        LodTile west=store.getOrCreate(0,-1,0,0);
        for(int i=0;i<256;++i){
            west.setCell(i,63,0xff3355aa,0x44334455,9<<4,1<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));
            west.setGround(i,45,0);
            if((i&15)>=8)t.setGround(i,53,0);
        }
        mesh=mesher.build(new LodMesher.Input(store,t,LodMesher.captureHeights(store,t),0,0,true,false));
        data=ByteBuffer.wrap(mesh.data).order(ByteOrder.LITTLE_ENDIAN);
        int walls=0;
        for(int v=0;v<mesh.vertexCount;v+=4){
            int at=v*24,info=data.getInt(at+20);
            if((info&(1<<18))!=0||(info&(1<<21))==0||((info>>16)&3)==0)continue;
            float x=data.getFloat(at),low=Float.POSITIVE_INFINITY,high=Float.NEGATIVE_INFINITY;
            for(int vertex=0;vertex<4;++vertex){
                if(data.getFloat(at+vertex*24)!=x)throw new AssertionError("Bed step is not vertical");
                float y=data.getFloat(at+vertex*24+4);low=Math.min(low,y);high=Math.max(high,y);
            }
            if(Math.abs(x-.01f)<.0001f){if(Math.abs(low-45)>.03||high!=48)throw new AssertionError("Across-chunk step is not at its measured heights");}
            else if(Math.abs(x-8.01f)<.0001f){if(Math.abs(low-48)>.03||high!=53)throw new AssertionError("Interior step is not at its measured heights");}
            else throw new AssertionError("Bed wall had no measured neighboring bed at x="+x+" y="+low+".."+high+" info="+Integer.toHexString(info));
            if((info&65535)!=(LodColors.sideIcon(1<<4))||(info&(1<<19))==0)throw new AssertionError("Bed wall lost side material or lighting");
            ++walls;
        }
        if(walls!=2)throw new AssertionError("Each constant submerged bed step must merge into a single wall");
        LodTile nearby=store.getOrCreate(2,-1,-1,0);
        fillWater(nearby,48);
        LodTile nearbyWest=store.getOrCreate(2,-2,-1,0);
        fillWater(nearbyWest,45);
        mesh=mesher.build(new LodMesher.Input(store,nearby,LodMesher.captureHeights(store,nearby),-64,-64,true,false));
        data=ByteBuffer.wrap(mesh.data).order(ByteOrder.LITTLE_ENDIAN);
        int coarseBed=0;
        for(int at=0;at<mesh.dataLength;at+=4*LodMesher.VERTEX_BYTES){
            int info=data.getInt(at+20);
            if((info&(1<<18))!=0||(info&(1<<21))==0)continue;
            switch ((info>>16)&3) {
                case 0 -> {
                    if(data.getFloat(at+4)!=48||data.getFloat(at+2*LodMesher.VERTEX_BYTES)<63.99f)
                        throw new AssertionError("The near LOD bed must fill its four-block grid at sampled depth");
                    coarseBed|=1;
                }
                case 1 -> {
                    if(Math.abs(data.getFloat(at)-.01f)>.0001||Math.abs(data.getFloat(at+4)-45)>.09)
                        throw new AssertionError("The near LOD bed step must meet its neighboring bed");
                    coarseBed|=2;
                }
            }
        }
        if(coarseBed!=3||mesh.waterSurfaceVertices!=4)throw new AssertionError("Near coarse water lost its bed or surface");
        LodTile distant=store.getOrCreate(3,1,1,0);
        fillWater(distant,48);
        mesh=mesher.build(new LodMesher.Input(store,distant,LodMesher.captureHeights(store,distant),0,0,true,false));
        if(mesh.waterSurfaceVertices!=0)throw new AssertionError("Distant water must stay in the opaque composite pass");
        data=ByteBuffer.wrap(mesh.data).order(ByteOrder.LITTLE_ENDIAN);
        for(int v=0;v<mesh.vertexCount;++v){int info=data.getInt(v*24+20);if((info&(1<<18))==0&&(info&(1<<21))!=0)throw new AssertionError("Coarse distant water gained an extra bed layer");}
        System.out.println("PASS: water height and draw ranges, merged physical beds and steps at near detail, distant composite");
    }

    private static void fillWater(LodTile tile,int depth){
        for(int i=0;i<256;++i){
            tile.setCell(i,63,0xff3355aa,0x44334455,9<<4,1<<4,(byte)(LodTile.KNOWN|LodTile.CENTER));
            tile.setGround(i,depth,0);
        }
    }
}

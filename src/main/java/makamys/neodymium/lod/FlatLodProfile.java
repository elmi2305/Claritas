package makamys.neodymium.lod;

import net.minecraft.src.FlatGeneratorInfo;
import java.io.*;
import java.util.*;
import static makamys.neodymium.lod.LodMath.*;

/** Exact uniform fallback for undecorated flat presets. Saved/client samples
 * replace it; this class never populates structures or changes world chunks. */
final class FlatLodProfile {
    static final int MAX_DETAIL_LEVEL = 3;
    final LodSample sample;
    private boolean resolved;
    private int color,aux,top,side,groundColor;
    FlatLodProfile(FlatGeneratorInfo preset){sample=LodSampler.sampleFlat(0,0,preset);}
    float surfaceHeight(){return sample.height[0]+LodColors.surfaceOffset((sample.block[0]&65535)<<4|(sample.meta[0]&15));}
    boolean differs(LodSample s){
        for(int i=0;i<CELL_COUNT;++i)if(s.detached[i]!=0 || s.height[i]!=sample.height[0] || s.block[i]!=sample.block[0]
                ||s.meta[i]!=sample.meta[0] ||s.depth[i]!=sample.depth[0] ||s.floorBlock[i]!=sample.floorBlock[0]
                ||s.floorMeta[i]!=sample.floorMeta[0] ||s.biome[i]!=sample.biome[0])return true;
        return false;
    }
    void seed(LodTile tile){
        if(tile.isCompleteFor())return;
        if(!LodColors.isReady())LodColors.ensureBuilt();
        if(!LodColors.isReady())return;
        if(!resolved){
            int id=sample.block[0]&65535,meta=sample.meta[0]&15,biome=sample.biome[0]&255;
            top=id<<4|meta;side=(sample.sideBlock[0]&65535)<<4|(sample.sideMeta[0]&15);
            color=LodStore.quantize(LodColors.topColor(id,meta,biome));
            if(sample.depth[0]>0){
                side=(sample.floorBlock[0]&65535)<<4|(sample.floorMeta[0]&15);
                int floor=LodColors.topColor(sample.floorBlock[0]&65535,sample.floorMeta[0]&15,biome);
                aux=LodStore.quantize((floor&0xffffff)|(Math.max(0,15-3*(sample.depth[0]&255))*17)<<24);
            }else aux=LodStore.quantize(LodColors.sideColor(side>>4,side&15,biome));
            groundColor=sample.groundHeight[0]<sample.height[0]
                    ?LodStore.quantize(LodColors.topColor(sample.groundBlock[0]&65535,sample.groundMeta[0]&15,biome)):0;
            resolved=true;
        }
        boolean changed=false;
        for(int i=0;i<CELL_COUNT;++i)if((tile.flags[i]&LodTile.CENTER)==0){
            tile.setCell(i,sample.height[0],color,aux,top,side,(byte)(LodTile.KNOWN|LodTile.CENTER));
            tile.setGround(i,sample.groundHeight[0],groundColor);tile.setProvStride(i,(byte)0);changed=true;
            tile.setDetached(i,0);
        }
        if(changed){++tile.dataVersion;++tile.meshInputVersion;}
    }
    /** Only read the Anvil location table, not payloads for unsaved chunks. */
    static List<Long> savedChunks(File region)throws IOException{
        String[] parts=region.getName().split("\\.");List<Long> keys=new ArrayList<>();
        if(parts.length!=4||!parts[0].equals("r")||!parts[3].equals("mca"))return keys;
        int rx,rz;try{rx=Integer.parseInt(parts[1]);rz=Integer.parseInt(parts[2]);}catch(NumberFormatException e){return keys;}
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(region)))){
            for(int i=0;i<1024;++i){int location=in.readInt();
                if((location>>>8)>=2 && (location&255)!=0)keys.add(chunkKey((rx<<5)+(i&31),(rz<<5)+(i>>5)));
            }
        }
        return keys;
    }
}

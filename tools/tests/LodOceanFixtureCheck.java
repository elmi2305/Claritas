package makamys.neodymium.lod;

import java.io.*;
import java.util.zip.*;
import net.minecraft.src.*;

/** Check sampled water against the exposed surface in a read-only Anvil fixture. */
public class LodOceanFixtureCheck {
    static NBTTagCompound read(File world,int cx,int cz)throws Exception{
        File region=new File(world,"region/r."+(cx>>5)+"."+(cz>>5)+".mca");if(!region.isFile())return null;
        try(RandomAccessFile file=new RandomAccessFile(region,"r")){
            file.seek(((cx&31)+(cz&31)*32)*4L);int location=file.readInt();if(location==0)return null;
            file.seek((location>>>8)*4096L);int length=file.readInt(),compression=file.readUnsignedByte();
            if(length<=1||length>(location&255)*4096-4)throw new IOException("Invalid chunk length");
            byte[] bytes=new byte[length-1];file.readFully(bytes);
            InputStream stream=compression==2?new InflaterInputStream(new ByteArrayInputStream(bytes))
                    :compression==1?new GZIPInputStream(new ByteArrayInputStream(bytes)):null;
            if(stream==null)throw new IOException("Unsupported chunk compression "+compression);
            try(DataInputStream input=new DataInputStream(stream)){return CompressedStreamTools.read(input).getCompoundTag("Level");}
        }
    }
    static int nibble(byte[] bytes,int index){return bytes==null?0:(bytes[index>>1]>>((index&1)*4))&15;}
    public static void main(String[] args)throws Exception{
        if(args.length<1)throw new IllegalArgumentException("Pass the immutable fixture world path");
        LodMeshHeightSnapshotCheck.initializeBlocks();
        int chunks=0,ocean=0,waterX=0,waterZ=0,waterDepth=0,waterTop=0;double nearest=Double.POSITIVE_INFINITY;
        for(int cz=8;cz<=39;++cz)for(int cx=4;cx<=35;++cx){
            NBTTagCompound level=read(new File(args[0]),cx,cz);if(level==null)continue;++chunks;
            byte[][] blocks=new byte[16][],add=new byte[16][];int top=-1;
            NBTTagList sections=level.getTagList("Sections");
            for(int section=0;section<sections.tagCount();++section){NBTTagCompound s=(NBTTagCompound)sections.tagAt(section);int y=s.getByte("Y")&255;if(y>=16)continue;
                blocks[y]=s.getByteArray("Blocks");add[y]=s.hasKey("Add")?s.getByteArray("Add"):null;
                if(blocks[y].length==4096)top=Math.max(top,y*16+15);
            }
            LodSample sampled=LodSampler.sampleNBT(level,cx,cz,LodSample.SOURCE_DISK,-1);
            for(int cell=0;cell<256;++cell){
                int exposed=top;
                int id=0;
                while(exposed>=0){
                    byte[] section=blocks[exposed>>4];
                    int index=(exposed&15)*256+cell;
                    id=0;
                    if(section!=null && section.length==4096)
                        id=(section[index]&255) | (nibble(add[exposed>>4],index)<<8);
                    if(LodSampler.isSurface(id))break;
                    --exposed;
                }
                if(!LodSampler.isWater(id))continue;
                ++ocean;
                int wx=cx*16+(cell&15),wz=cz*16+(cell>>4),depth=sampled.depth[cell]&255;
                double distance=Math.hypot(wx-240.5,wz-328.5);
                if(depth>=4&&depth<=12&&distance<nearest){nearest=distance;waterX=wx;waterZ=wz;waterDepth=depth;waterTop=exposed+1;}
                if(sampled.height[cell]!=exposed+1||!LodSampler.isWater(sampled.block[cell]&65535)){
                    throw new AssertionError("Ocean at x="+wx+" z="+wz+" expected water top="+(exposed+1)
                            +" sampled top="+sampled.height[cell]+" block="+(sampled.block[cell]&65535));
                }
            }
        }
        if(ocean==0)throw new AssertionError("Fixture contains no exposed water in the checked area");
        System.out.println("PASS: "+ocean+" exposed water columns have the correct surface across "+chunks+" saved chunks");
        if(Double.isFinite(nearest))System.out.println("Near-water camera witness x="+waterX+" z="+waterZ+" surface="+waterTop+" depth="+waterDepth+" distanceFromHorizonCamera="+nearest);
    }
}

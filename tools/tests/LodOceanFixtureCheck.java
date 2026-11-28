package makamys.neodymium.lod;

import java.io.*;
import java.lang.reflect.Method;
import java.util.zip.*;
import net.minecraft.src.*;

/** Read-only real-world witness: compare the previous sampling path with actual intact ocean columns. */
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
        Method scan=LodSampler.class.getDeclaredMethod("scan",LodSample.class,int.class,LodSampler.Column.class,int.class);scan.setAccessible(true);
        int chunks=0,ocean=0,lost=0,waterX=0,waterZ=0,waterDepth=0;double nearest=Double.POSITIVE_INFINITY;
        for(int cz=8;cz<=39;++cz)for(int cx=4;cx<=35;++cx){
            NBTTagCompound level=read(new File(args[0]),cx,cz);if(level==null)continue;++chunks;
            byte[][] blocks=new byte[16][],add=new byte[16][],data=new byte[16][];int top=-1;
            NBTTagList sections=level.getTagList("Sections");
            for(int section=0;section<sections.tagCount();++section){NBTTagCompound s=(NBTTagCompound)sections.tagAt(section);int y=s.getByte("Y")&255;if(y>=16)continue;
                blocks[y]=s.getByteArray("Blocks");data[y]=s.getByteArray("Data");add[y]=s.hasKey("Add")?s.getByteArray("Add"):null;
                if(blocks[y].length==4096)top=Math.max(top,y*16+15);
            }
            LodSample fixed=LodSampler.sampleNBT(level,cx,cz,LodSample.SOURCE_DISK,-1);
            for(int cell=0;cell<256;++cell){
                final int column=cell;
                LodSampler.Column access=new LodSampler.Column(){public int id(int y){byte[] b=blocks[y>>4];if(b==null||b.length!=4096)return 0;int i=(y&15)*256+column;return (b[i]&255)|(nibble(add[y>>4],i)<<8);}
                    public int meta(int y){return nibble(data[y>>4],(y&15)*256+column);}};
                int exposed=top;while(exposed>=0&&!LodSampler.isSurface(access.id(exposed)))--exposed;
                if(exposed<0||!LodSampler.isWater(access.id(exposed)))continue;++ocean;
                int wx=cx*16+(cell&15),wz=cz*16+(cell>>4),depth=fixed.depth[cell]&255;
                double distance=Math.hypot(wx-240.5,wz-328.5);
                if(depth>=4&&depth<=12&&distance<nearest){nearest=distance;waterX=wx;waterZ=wz;waterDepth=depth;}
                int roof=-1,base=-1,groundTop=top;
                for(int y=top;y>=0;--y){int id=access.id(y);
                    if(LodSampler.isSurface(id)){if(roof<0&&!LodSampler.isTree(id)&&!Block.blocksList[id].blockMaterial.isLiquid())roof=y;base=y;}
                    else if(roof>=0&&base-y>=24){groundTop=y;break;}
                }
                LodSample previous=new LodSample(cx,cz,LodSample.SOURCE_DISK);scan.invoke(null,previous,cell,access,groundTop);
                if(previous.height[cell]==exposed+1&&LodSampler.isWater(previous.block[cell]&65535))continue;
                if(fixed.height[cell]!=exposed+1||!LodSampler.isWater(fixed.block[cell]&65535))throw new AssertionError("Fixed sampler still loses actual surface water");
                if(lost++<16)System.out.println("Witness x="+(cx*16+(cell&15))+" z="+(cz*16+(cell>>4))+" physicalWaterTop="+(exposed+1)+" previousLodTop="+previous.height[cell]+" fixedLodTop="+fixed.height[cell]+" bedTop="+(fixed.height[cell]-(fixed.depth[cell]&255)));
            }
        }
        if(lost==0)throw new AssertionError("This fixture area does not reproduce the lost-ocean sampling failure");
        System.out.println("PASS: "+chunks+" saved chunks read without writes; "+ocean+" physical ocean columns; "+lost+" previously lost surfaces restored to their actual water height");
        System.out.println("Near-water camera witness x="+waterX+" z="+waterZ+" surface=63 depth="+waterDepth+" distanceFromHorizonCamera="+nearest);
    }
}

package makamys.neodymium.lod;

import java.io.*;
import java.util.Arrays;

/** Immutable vertical block runs for a one-block tile. They preserve tree
 * crowns and, on uniform flat terrain, the walls and roofs above the preset. */
public final class LodVegetation {
    public final int[][] columns;
    public final short[] groundState;
    public final byte[] biomes;

    LodVegetation(int[][] columns, short[] groundState, byte[] biomes) {
        this.columns=columns;this.groundState=groundState;this.biomes=biomes;
    }
    static final class Builder {
        private static final int[] EMPTY = new int[0];
        private final int flatBaseHeight;
        final int[][] columns=new int[256][];
        final short[] ground=new short[256];
        final byte[] biomes=new byte[256];
        final short[] heights=new short[256];
        Builder(int flatBaseHeight){this.flatBaseHeight=flatBaseHeight;}

        private boolean isDetail(int id, int y, int detailFloor){
            if (detailFloor < 0 || y < detailFloor)
                return flatBaseHeight < 0 && LodSampler.isTree(id);
            return LodSampler.isSurface(id) && !LodSampler.isWater(id)
                    && net.minecraft.src.Block.blocksList[id].blockMaterial!=net.minecraft.src.Material.ice;
        }

        void scan(int i,LodSampler.Column col,int top,int biome,long detached) {
            int[] runs=EMPTY;int count=0;
            int detailFloor = detached == 0 ? flatBaseHeight : DetachedSurface.bottom(detached);
            for(int y=top;y>=0;--y){
                int id=col.id(y);
                if(isDetail(id,y,detailFloor)){
                    int state=id<<4|LodSampler.visibleMeta(id,col.meta(y));int hi=y;
                    int minY=Math.max(0,flatBaseHeight);
                    while(y>minY && col.id(y-1)==id && LodSampler.visibleMeta(id,col.meta(y-1))==(state&15))--y;
                    if(count==runs.length)runs=Arrays.copyOf(runs,Math.max(4,count*2));
                    runs[count++]=y | hi<<8 | state<<16;
                }else if((detached == 0 || y < detailFloor) && LodSampler.isSurface(id)){
                    ground[i]=(short)(id<<4|LodSampler.visibleMeta(id,col.meta(y)));heights[i]=(short)(y+1);break;
                }
            }
            columns[i]=count==0?EMPTY:Arrays.copyOf(runs,count);biomes[i]=(byte)biome;
        }
        LodVegetation build(){return new LodVegetation(columns,ground,biomes);}
        void finish(LodSample sample){
            sample.vegetation=build();
            for(int i=0;i<256;++i)if(columns[i].length>0 && (heights[i]>0 || flatBaseHeight>=0)){
                sample.groundHeight[i]=heights[i];sample.groundBlock[i]=(short)((ground[i]&65535)>>4);
                sample.groundMeta[i]=(byte)(ground[i]&15);
            }
        }
    }
    boolean hasGroundDetail(int i, long detached) {
        int[] runs = columns[i];
        return runs.length > 0 && (detached == 0 || (runs[runs.length - 1] & 255) < DetachedSurface.bottom(detached));
    }
    boolean same(LodVegetation other){
        return other!=null && Arrays.deepEquals(columns,other.columns)
                && Arrays.equals(groundState,other.groundState)&&Arrays.equals(biomes,other.biomes);
    }
    void write(DataOutput out)throws IOException{
        for(int i=0;i<256;++i){out.writeShort(groundState[i]);out.writeByte(biomes[i]);
            out.writeShort(columns[i].length);for(int run:columns[i])out.writeInt(run);}
    }
    static LodVegetation read(DataInput in)throws IOException{
        int[][] columns=new int[256][];short[] ground=new short[256];byte[] biomes=new byte[256];
        for(int i=0;i<256;++i){ground[i]=in.readShort();biomes[i]=in.readByte();int n=in.readUnsignedShort();
            if(n>256)throw new IOException("Invalid tree run count: "+n);
            columns[i]=new int[n];for(int k=0;k<n;++k)columns[i][k]=in.readInt();}
        return new LodVegetation(columns,ground,biomes);
    }
}

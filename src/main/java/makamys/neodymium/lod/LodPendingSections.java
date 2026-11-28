package makamys.neodymium.lod;

import gnu.trove.map.hash.TLongLongHashMap;
import gnu.trove.iterator.TLongLongIterator;
import java.util.Arrays;

/** Exact section occupancy for one synchronous native-occlusion query batch. */
public final class LodPendingSections {
    private final TLongLongHashMap columns=new TLongLongHashMap();
    private long occupiedHeights;
    private int[] outside=new int[48];
    private int outsideCount;
    public void clear(){columns.clear();occupiedHeights=0;outsideCount=0;}
    public void add(int cx,int sectionY,int cz){
        if(sectionY<-16||sectionY>47){
            if(outsideCount+3>outside.length)outside=Arrays.copyOf(outside,outside.length*2);
            outside[outsideCount++]=cx;outside[outsideCount++]=sectionY;outside[outsideCount++]=cz;return;
        }
        long key=LodKeyHash.mix(LodMath.chunkKey(cx,cz)),bit=1L<<(sectionY+16);
        columns.put(key,columns.get(key)|bit);occupiedHeights|=bit;
    }
    public boolean blocked(int minCx,int maxCx,int minCz,int maxCz,int minY,int maxY){
        if(maxCx<minCx||maxCz<minCz||maxY<=minY)return true;
        long low=Math.floorDiv((long)minY-1,16),high=Math.floorDiv((long)maxY,16);
        for(int i=0;i<outsideCount;i+=3)
            if(outside[i]>=minCx&&outside[i]<=maxCx&&outside[i+2]>=minCz&&outside[i+2]<=maxCz
                    &&outside[i+1]>=low&&outside[i+1]<=high)return true;
        int first=(int)Math.max(-16,low),last=(int)Math.min(47,high);
        if(first>last)return false;
        long mask=(-1L<<(first+16))&(-1L>>>(47-last));
        if((occupiedHeights&mask)==0)return false;
        long width=(long)maxCx-minCx+1,height=(long)maxCz-minCz+1;
        if(width<=columns.size()&&height<=columns.size()&&width*height<=columns.size()){
            for(long x=minCx;x<=maxCx;++x)for(long z=minCz;z<=maxCz;++z)
                if((columns.get(LodKeyHash.mix(LodMath.chunkKey((int)x,(int)z)))&mask)!=0)return true;
        }else{
            for(TLongLongIterator it=columns.iterator();it.hasNext();){
                it.advance();if((it.value()&mask)==0)continue;long key=LodKeyHash.unmix(it.key());
                int x=LodMath.chunkKeyX(key),z=LodMath.chunkKeyZ(key);
                if(x>=minCx&&x<=maxCx&&z>=minCz&&z<=maxCz)return true;
            }
        }
        return false;
    }
}

package makamys.neodymium.lod;
import java.util.*;

/** Bitmap oracle for allocations, fragmentation, coalescing and packed page layout. */
public class LodPageRangesCheck {
    public static void main(String[] args){
        Random random=new Random(0x7061676573L);LodPageRanges page=new LodPageRanges(2048);
        boolean[] occupied=new boolean[2048];List<int[]> live=new ArrayList<>();
        for(int iteration=0;iteration<100000;++iteration){
            if(live.isEmpty()||random.nextBoolean()){
                int count=1+random.nextInt(128),expected=-1,run=0;
                for(int i=0;i<occupied.length;++i){run=occupied[i]?0:run+1;if(run>=count){expected=i-count+1;break;}}
                int first=page.allocate(count);if(first!=expected)throw new AssertionError("Allocation oracle at "+iteration);
                if(first>=0){Arrays.fill(occupied,first,first+count,true);live.add(new int[]{first,count});}
            }else{
                int[] range=live.remove(random.nextInt(live.size()));page.release(range[0],range[1]);Arrays.fill(occupied,range[0],range[0]+range[1],false);
            }
            int used=0,run=0,largest=0;for(boolean value:occupied){if(value){++used;run=0;}else largest=Math.max(largest,++run);}
            if(page.used()!=used||page.largestFree()!=largest)throw new AssertionError("Free-space oracle at "+iteration);
        }
        for(int[] range:live)page.release(range[0],range[1]);if(page.used()!=0||page.largestFree()!=2048)throw new AssertionError("Full release did not coalesce");
        page.packed(1024);if(page.allocate(1024)!=1024||page.allocate(1)!=-1)throw new AssertionError("Packed free range");
        page.release(0,1024);boolean rejected=false;try{page.release(0,1);}catch(IllegalArgumentException expected){rejected=true;}
        if(!rejected)throw new AssertionError("Double release accepted");
        System.out.println("PASS: 100000 page allocations/releases match independent bitmap and largest-range oracle; packed layout, coalescing and double-release rejection hold");
    }
}

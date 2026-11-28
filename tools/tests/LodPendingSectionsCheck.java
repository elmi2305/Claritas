package makamys.neodymium.lod;

import java.util.*;

/** Compare spatial occupancy with independent section/voxel intersections. */
public class LodPendingSectionsCheck {
    public static void main(String[] args){
        LodPendingSections index=new LodPendingSections();Random random=new Random(0x707269736dL);int queries=0;
        for(int round=0;round<500;++round){
            index.clear();List<int[]> sections=new ArrayList<>();
            for(int i=0,n=random.nextInt(512);i<n;++i){
                int x=random.nextInt(65)-32,z=random.nextInt(65)-32;
                int y=i%17==0?(random.nextBoolean()?100000:-100000):random.nextInt(80)-24;
                sections.add(new int[]{x,y,z});index.add(x,y,z);if(i%3==0)index.add(x,y,z);
            }
            for(int q=0;q<200;++q){
                int x0=random.nextInt(65)-32,x1=x0+random.nextInt(65),z0=random.nextInt(65)-32,z1=z0+random.nextInt(65);
                int low=q%19==0?(q%2==0?1600000:-1600000):random.nextInt(1600)-800,high=low+1+random.nextInt(96);
                boolean expected=false;
                for(int[] s:sections){
                    long y=s[1]*16L;
                    expected|=s[0]>=x0&&s[0]<=x1&&s[2]>=z0&&s[2]<=z1&&y+16>(long)low-1&&y<(long)high+1;
                }
                if(index.blocked(x0,x1,z0,z1,low,high)!=expected)throw new AssertionError("Independent prism oracle differs at "+round+":"+q);
                ++queries;
            }
        }
        index.clear();index.add(Integer.MIN_VALUE,0,Integer.MAX_VALUE);
        if(!index.blocked(Integer.MIN_VALUE,Integer.MAX_VALUE,Integer.MIN_VALUE,Integer.MAX_VALUE,0,16))throw new AssertionError("Huge prism overflow");
        index.clear();if(index.blocked(-10,10,-10,10,-256,768))throw new AssertionError("Batch clear retained sections");
        if(!index.blocked(1,0,0,1,0,16)||!index.blocked(0,1,0,1,16,16))throw new AssertionError("Invalid volume admitted");
        System.out.println("PASS: "+queries+" independent voxel/prism queries, duplicate sections, outlying heights, full integer coordinates and batch clearing");
    }
}

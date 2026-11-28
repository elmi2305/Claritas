package makamys.neodymium.lod;

import java.util.*;

/** Stable identity/order oracle while yielding at arbitrary merge positions. */
public class LodIncrementalSortCheck {
    record Item(double priority,int original){}
    public static void main(String[] args){
        Random random=new Random(0x736c696365L);long elements=0,yields=0;
        Comparator<Item> comparator=(a,b)->Double.compare(a.priority,b.priority);
        for(int test=0;test<300;++test){
            int n=test<10?test:test==10?8193:test==11?16385:test==12?65537:random.nextInt(4000);List<Item> input=new ArrayList<>();
            for(int i=0;i<n;++i)input.add(new Item(i%23==0?Double.POSITIVE_INFINITY:random.nextInt(64),i));
            List<Item> expected=new ArrayList<>(input);expected.sort(comparator);
            LodIncrementalSort<Item> sort=new LodIncrementalSort<>(input,comparator);
            if(n>1&&sort.step(0))throw new AssertionError("Expired deadline did not yield");
            while(!sort.step(Long.MAX_VALUE,1+random.nextInt(37)))++yields;
            if(sort.size()!=n)throw new AssertionError("Lost items");
            for(int i=0;i<n;++i)if(sort.get(i)!=expected.get(i))throw new AssertionError("Unstable or incorrect merge");
            elements+=n;
        }
        System.out.println("PASS: "+elements+" element identities match the stable-sort oracle across "+yields+" yields");
    }
}

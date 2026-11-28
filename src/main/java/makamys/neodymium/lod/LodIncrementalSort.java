package makamys.neodymium.lod;

import java.util.Comparator;
import java.util.List;

/** Stable bottom-up merge sort that can yield between individual output elements. */
final class LodIncrementalSort<T> {
    private Object[] source,target;
    private final Comparator<? super T> comparator;
    private final int size;
    private int width=1,left,mid,end,i,j,out;
    private boolean merging,done;

    LodIncrementalSort(List<T> input,Comparator<? super T> comparator){
        source=input.toArray();target=new Object[source.length];size=source.length;
        this.comparator=comparator;done=size<2;
    }
    boolean step(long deadline){return step(deadline,Integer.MAX_VALUE);}
    @SuppressWarnings("unchecked")
    boolean step(long deadline,int outputBudget){
        int outputs=0;
        while(!done){
            if(outputs>=outputBudget||(outputs&63)==0&&System.nanoTime()>=deadline)return false;
            if(!merging){
                if(left>=size){Object[] swap=source;source=target;target=swap;left=0;width*=2;}
                if(width>=size){done=true;break;}
                mid=Math.min(size,left+width);end=Math.min(size,mid+width);i=left;j=mid;out=left;merging=true;
            }
            if(i<mid&&(j>=end||comparator.compare((T)source[i],(T)source[j])<=0))target[out++]=source[i++];
            else target[out++]=source[j++];
            ++outputs;
            if(out==end){left=end;merging=false;}
        }
        return true;
    }
    int size(){return size;}
    @SuppressWarnings("unchecked") T get(int index){
        if(!done)throw new IllegalStateException("Sort is not complete");
        return (T)source[index];
    }
}

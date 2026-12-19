package makamys.neodymium.lod;

import java.util.ArrayList;
import java.util.List;
import java.util.IdentityHashMap;
import static makamys.neodymium.lod.LodMath.*;

/** Resumable parent/child coverage selection. Published draw lists are never edited. */
final class LodDrawSelection<T> {
    static final int FULL_DRAW_MASK = 0xffff;
    private static final int ALL_QUADRANTS = 0b1111;
    private static final int VISIT = 0, CHILDREN = 1, ROLLBACK_SUBTREE = 2, ROLLBACK_CHILD = 3;

    interface Access<T> {
        T get(int level,int x,int z);
        boolean split(int level,int x,int z);
        boolean ready(T tile);
        boolean drawable(T tile);
        boolean provisional(T tile);
        boolean mostlyKnown(T tile);
        void touch(T tile);
        default boolean partialCoverage(){return false;}
        default boolean cachedChildren(){return false;}
        default void requestFallback(T tile){}
        default boolean trackLoadingFog(){return false;}
        default void replaced(T tile){}
        default boolean clipWorld(){return false;}
        default boolean visibleHole(int level,int x,int z){return false;}
    }
    private final Access<T> access;
    private final boolean partialCoverage;
    private final boolean trackLoadingFog;
    private final boolean clipWorld;
    private final double x,z,radius;
    private final int top,minX,maxX,minZ,maxZ;
    private int rootX,rootZ,depth;
    private boolean done;
    private final Frame<T>[] frames;
    final List<T> draws=new ArrayList<>();
    final IdentityHashMap<T,Integer> fallbackMasks=new IdentityHashMap<>();
    double coverage,visibleCoverage;
    private static final class Frame<T> {
        int level,x,z,phase,child,mark,childMark,fallbackMask,coveredQuadrants;
        boolean ancestorReady,selfReady,parentFallback;
        T tile;
        void set(int level,int x,int z,boolean ancestorReady,boolean parentFallback){
            this.level=level;this.x=x;this.z=z;
            this.ancestorReady=ancestorReady;this.parentFallback=parentFallback;
            phase=VISIT;child=0;fallbackMask=0;coveredQuadrants=0;tile=null;
        }
    }
    @SuppressWarnings("unchecked")
    LodDrawSelection(double x,double z,double radius,int top,int minX,int maxX,int minZ,int maxZ,Access<T> access){
        this.x=x;this.z=z;this.radius=radius;this.top=top;this.minX=minX;this.maxX=maxX;this.minZ=minZ;this.maxZ=maxZ;
        rootX=minX;rootZ=minZ;this.access=access;coverage=visibleCoverage=radius;
        partialCoverage=access.partialCoverage();
        trackLoadingFog=access.trackLoadingFog();
        clipWorld=access.clipWorld();
        frames=(Frame<T>[])new Frame<?>[top+1];for(int i=0;i<frames.length;++i)frames[i]=new Frame<>();
    }
    boolean step(long deadline){return step(deadline,Integer.MAX_VALUE);}

    /** An unfinished traversal may still fall back to a mesh it has already tested. */
    boolean hasPendingFallback(T tile){
        for(int i=0;i<depth;++i)if(frames[i].tile==tile&&frames[i].selfReady)return true;
        return false;
    }

    boolean step(long deadline,int operations){
        while(!done&&operations-->0&&System.nanoTime()<deadline){
            if(depth==0){
                if(rootX>maxX){done=true;break;}
                push(top,rootX,rootZ,false,false);
                if(++rootZ>maxZ){rootZ=minZ;++rootX;}
                continue;
            }
            Frame<T> f=frames[depth-1];
            if(f.phase==VISIT){
                int size=tileSizeBlocks(f.level);
                double distance=clipWorld?LodWorldBounds.distance(x,z,f.x*(double)size,f.z*(double)size,size)
                        :distToSquare(x,z,f.x*(double)size,f.z*(double)size,size);
                if(distance>radius){pop(ALL_QUADRANTS);continue;}
                f.tile=access.get(f.level,f.x,f.z);f.selfReady=f.tile!=null&&access.ready(f.tile);
                if(f.level==0||!access.split(f.level,f.x,f.z)){
                    if(f.selfReady){add(f.tile);pop(ALL_QUADRANTS);continue;}
                    if(f.level>0){
                        boolean all=true;
                        for(int k=0;k<4;++k){T child=access.get(f.level-1,f.x*2+(k&1),f.z*2+(k>>1));all&=child!=null&&access.ready(child);}
                        if(all){
                            for(int k=0;k<4;++k){T child=access.get(f.level-1,f.x*2+(k&1),f.z*2+(k>>1));access.touch(child);add(child);}
                            pop(ALL_QUADRANTS);continue;
                        }
                        // A camera turn can coarsen past several levels whose parents
                        // were never meshed. Keep the cached fine descendants, yielding
                        // through the existing traversal rather than opening a hole.
                        if(access.cachedChildren()){
                            boolean cached=false;
                            for(int k=0;k<4;++k)cached|=access.get(f.level-1,f.x*2+(k&1),f.z*2+(k>>1))!=null;
                            if(cached){f.mark=draws.size();f.phase=CHILDREN;continue;}
                        }
                    }
                    if(!f.ancestorReady){
                        if(f.tile!=null&&access.provisional(f.tile)){
                            add(f.tile);if(!access.mostlyKnown(f.tile))markHole(f,distance);
                        }else markHole(f,distance);
                    }
                    pop(0);continue;
                }
                f.mark=draws.size();f.phase=CHILDREN;
            }else if(f.phase==CHILDREN){
                if(f.child<4){
                    int child=f.child++;
                    f.childMark=draws.size();
                    push(f.level-1,f.x*2+(child>>1),f.z*2+(child&1),
                            f.ancestorReady||f.selfReady,partialCoverage&&f.selfReady);
                }else if(f.coveredQuadrants==ALL_QUADRANTS){
                    if(f.selfReady)access.replaced(f.tile);
                    pop(ALL_QUADRANTS);
                }else{
                    if(f.tile!=null)access.requestFallback(f.tile);
                    if(f.selfReady&&partialCoverage){
                        access.touch(f.tile);
                        if(access.drawable(f.tile)){
                            draws.add(f.tile);
                            if(f.fallbackMask!=FULL_DRAW_MASK)fallbackMasks.put(f.tile,f.fallbackMask);
                        }
                        pop(ALL_QUADRANTS);
                    }else if(f.selfReady)f.phase=ROLLBACK_SUBTREE;
                    else pop(f.parentFallback?f.coveredQuadrants:0);
                }
            }else if(f.phase==ROLLBACK_CHILD){
                if(draws.size()>f.childMark)removeLast();else f.phase=CHILDREN;
            }else{
                // A coarse fallback can replace thousands of descendants. The
                // rollback yields too, rather than hiding an unbounded list clear.
                if(draws.size()>f.mark)removeLast();
                else {access.touch(f.tile);add(f.tile);pop(ALL_QUADRANTS);}
            }
        }
        return done;
    }
    private void push(int level,int x,int z,boolean ancestorReady,boolean parentFallback){
        frames[depth++].set(level,x,z,ancestorReady,parentFallback);
    }

    /** A child can expose whole grandchildren when a ready parent covers the gaps.
     * Roll back any incomplete grandchild so the 4×4 fallback mask partitions the
     * surface without overlapping submitted descendants. */
    private void pop(int quadrants){
        frames[--depth].tile=null;
        if(depth==0)return;
        Frame<T> parent=frames[depth-1];
        int child=parent.child-1,x=child>>1,z=child&1;
        if(quadrants==ALL_QUADRANTS){
            parent.coveredQuadrants|=1<<(x+2*z);
        }else if(partialCoverage&&parent.selfReady){
            int missing=ALL_QUADRANTS^quadrants;
            int rows=(missing&0b0011)|((missing&0b1100)<<2);
            parent.fallbackMask|=rows<<(2*x+8*z);
        }else if(parent.parentFallback){
            parent.phase=ROLLBACK_CHILD;
        }
    }
    private void removeLast(){fallbackMasks.remove(draws.remove(draws.size()-1));}
    private void add(T tile){if(access.drawable(tile))draws.add(tile);}

    private void markHole(Frame<T> frame,double distance){
        coverage=Math.min(coverage,distance);
        if(trackLoadingFog&&distance<visibleCoverage&&access.visibleHole(frame.level,frame.x,frame.z))visibleCoverage=distance;
    }
}

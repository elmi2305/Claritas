package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.util.*;

/** Count actual initial selection demand and verify its projected cell bound at several heights. */
public final class LodCoverageSelectionCheck {
    static void set(LodManager m,String name,Object value)throws Exception{
        Field f=LodManager.class.getDeclaredField(name);f.setAccessible(true);f.set(m,value);
    }
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        Method allocate=u.getMethod("allocateInstance",Class.class),split=LodManager.class.getDeclaredMethod("shouldSplit",int.class,int.class,int.class,double.class,boolean.class);
        split.setAccessible(true);
        for(double height:new double[]{175,1000,2000,4000,8000,65536}){
            LodManager m=(LodManager)allocate.invoke(f.get(null),LodManager.class);
            LodView view=LodProjectionConeCheck.camera(-128.659808,height<1000?4:60,.396162);
            set(m,"store",new LodStore(r->r.state=LodStore.REGION_LOADED,false));set(m,"horizon",new TerrainHorizon());
            set(m,"splitTiles",new LodLongSet());set(m,"blockedRefinement",new LodLongSet());set(m,"view",view);
            set(m,"camX",240.5);set(m,"camZ",328.5);set(m,"camY",height);set(m,"selectionFarQuality",LodView.REFERENCE_FOCAL/8);
            set(m,"nearOne",512d);set(m,"nearTwo",768d);set(m,"nearFour",1024d);
            Deque<Long> stack=new ArrayDeque<>();for(int x=-2;x<=2;++x)for(int z=-2;z<=2;++z)stack.push(LodMath.tileKey(13,x,z));
            int[] levels=new int[15];int hidden=0;double maxPixels=0;
            while(!stack.isEmpty()){
                long key=stack.pop();int l=LodMath.keyLevel(key),tx=LodMath.keyX(key),tz=LodMath.keyZ(key),size=LodMath.tileSizeBlocks(l);
                double dx=tx*(double)size-240.5,dz=tz*(double)size-328.5,distance=LodMath.distToSquare(0,0,dx,dz,size);
                if(distance>262144)continue;
                if((boolean)split.invoke(m,l,tx,tz,distance,true)){
                    for(int a=0;a<2;++a)for(int b=0;b<2;++b)stack.push(LodMath.tileKey(l-1,tx*2+a,tz*2+b));
                }else if(view.visible(dx,dz,size,height)){
                    ++levels[l];double altitude=Math.max(0,height-256),range=Math.hypot(distance,altitude);
                    double pixels=view.horizontalPixelsPerBlock(dx,dz,size,height,range)*(1<<l);maxPixels=Math.max(maxPixels,pixels);
                    double edgeX=Math.max(0,Math.max(dx,-dx-size)),edgeZ=Math.max(0,Math.max(dz,-dz-size));
                    if(l>0&&Math.hypot(Math.max(edgeX,edgeZ),altitude)>=1024&&pixels>8.000001)
                        throw new AssertionError("Oversized initial cell "+pixels+" at height "+height);
                }else ++hidden;
            }
            System.out.println("height="+height+" visible="+Arrays.stream(levels).sum()+" hidden="+hidden+" levels="+Arrays.toString(levels)+" maxCellPixels="+maxPixels);
        }
        System.out.println("PASS: actual useful-size selection respects the distant eight-pixel cell bound");
    }
}

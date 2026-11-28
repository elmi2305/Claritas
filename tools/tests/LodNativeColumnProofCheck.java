package makamys.neodymium.mixin;
import java.lang.reflect.*;
import java.util.*;
import net.minecraft.src.WorldRenderer;

/** Exercise the actual native-column gate, including off-screen and negative sections. */
public class LodNativeColumnProofCheck {
    static final class View extends MixinRenderGlobal {
        @Override public void renderAllRenderLists(int pass,double partialTick){}
    }
    static Object unsafe;static Method instance;
    static <T> T blank(Class<T> type)throws Exception{return type.cast(instance.invoke(unsafe,type));}
    static WorldRenderer section(int x,int y,int z,boolean dirty)throws Exception{
        WorldRenderer r=blank(WorldRenderer.class);r.posX=x;r.posY=y;r.posZ=z;r.needsUpdate=dirty;r.isInFrustum=false;return r;
    }
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        unsafe=f.get(null);instance=u.getMethod("allocateInstance",Class.class);
        View view=blank(View.class);List<WorldRenderer> queue=new ArrayList<>();
        f=MixinRenderGlobal.class.getDeclaredField("worldRenderersToUpdate");f.setAccessible(true);f.set(view,queue);
        queue.add(null);WorldRenderer own=section(-16,240,-32,true),other=section(32,16,-32,true);
        queue.add(own);queue.add(other);
        if(view.claritas$occlusionReady()||view.claritas$occlusionColumnReady(-1,-2))throw new AssertionError("Off-screen dirty native face accepted");
        if(!view.claritas$occlusionColumnReady(-1,-2,60,90))throw new AssertionError("Unrelated Y=240 work blocked terrain volume");
        for(int height:new int[]{32,48,64,80,96,208,240}){
            own.posY=height;boolean expected=height!=48&&height!=64&&height!=80;
            if(view.claritas$occlusionColumnReady(-1,-2,64,80)!=expected)throw new AssertionError("CPU vertical boundary differs at "+height);
        }
        own.posY=240;
        if(!view.claritas$occlusionColumnReady(-3,-2))throw new AssertionError("Unrelated column blocked");
        own.needsUpdate=false;
        if(view.claritas$occlusionReady()||!view.claritas$occlusionColumnReady(-1,-2))throw new AssertionError("Independent clean column blocked");
        other.needsUpdate=false;
        if(!view.claritas$occlusionReady()||!view.claritas$occlusionColumnReady(0,-2))throw new AssertionError("Clean queued entries blocked");
        WorldRenderer adjacent=section(0,0,-32,true);queue.add(adjacent);
        if(view.claritas$occlusionColumnReady(-1,-2))throw new AssertionError("Adjacent boundary rebuild accepted");
        adjacent.needsUpdate=false;
        queue.add(section(-1,0,-17,true));
        if(view.claritas$occlusionColumnReady(-1,-2))throw new AssertionError("Negative coordinate floor changed");
        queue.clear();WorldRenderer varied=section(0,0,0,true);queue.add(varied);Random random=new Random(0x766f6c756d65L);
        for(int i=0;i<50000;++i){
            varied.posX=random.nextInt(257)-128;varied.posZ=random.nextInt(257)-128;varied.posY=(random.nextInt(21)-2)*16;varied.needsUpdate=random.nextBoolean();
            int cx=random.nextInt(17)-8,cz=random.nextInt(17)-8,low=random.nextInt(273)-16,high=low+1+random.nextInt(64);boolean vertical=false;
            for(int y=low-1;y<=high;++y)vertical|=Math.floorDiv(y,16)==Math.floorDiv(varied.posY,16);
            boolean blocked=varied.needsUpdate&&vertical&&Math.abs(Math.floorDiv(varied.posX,16)-cx)<=1&&Math.abs(Math.floorDiv(varied.posZ,16)-cz)<=1;
            if(view.claritas$occlusionColumnReady(cx,cz,low,high)==blocked)throw new AssertionError("Independent voxel/section oracle differs at "+i);
        }
        if(view.claritas$occlusionColumnReady(0,0,80,80))throw new AssertionError("Empty volume admitted");
        // A proof at chunk 8 can be buried inside a hill whose visible entering
        // face belongs to chunk 2. The proof's adjacent ring alone is insufficient.
        varied.posX=32;varied.posZ=0;varied.posY=64;varied.needsUpdate=true;
        if(!view.claritas$occlusionColumnReady(8,0,60,90))throw new AssertionError("Counterexample is not outside the old ring");
        if(view.claritas$occlusionVolumeReady(-2,9,-2,1,60,90))throw new AssertionError("Pending entering hill face admitted");
        varied.posY=240;
        if(!view.claritas$occlusionVolumeReady(-2,9,-2,1,60,90))throw new AssertionError("Unrelated sky section blocked ray prism");
        for(int i=0;i<50000;++i){
            int ax=random.nextInt(17)-8,bx=random.nextInt(17)-8,az=random.nextInt(17)-8,bz=random.nextInt(17)-8;
            int x0=Math.min(ax,bx)-1,x1=Math.max(ax,bx)+1,z0=Math.min(az,bz)-1,z1=Math.max(az,bz)+1;
            varied.posX=(random.nextInt(23)-11)*16;varied.posZ=(random.nextInt(23)-11)*16;varied.posY=(random.nextInt(21)-2)*16;
            int low=random.nextInt(273)-16,high=low+1+random.nextInt(64);boolean vertical=false;
            for(int y=low-1;y<=high;++y)vertical|=Math.floorDiv(y,16)==Math.floorDiv(varied.posY,16);
            boolean blocked=vertical&&Math.floorDiv(varied.posX,16)>=x0&&Math.floorDiv(varied.posX,16)<=x1
                    &&Math.floorDiv(varied.posZ,16)>=z0&&Math.floorDiv(varied.posZ,16)<=z1;
            if(view.claritas$occlusionVolumeReady(x0,x1,z0,z1,low,high)==blocked)throw new AssertionError("Ray prism oracle differs at "+i);
        }
        // The synchronous batch must match the original queue scan, then be
        // discarded so subsequent native mutations are observed immediately.
        view.claritas$beginOcclusionBatch();
        try{
            for(int i=0;i<10000;++i){
                int x0=random.nextInt(17)-8,x1=x0+random.nextInt(9),z0=random.nextInt(17)-8,z1=z0+random.nextInt(9);
                int low=random.nextInt(273)-16,high=low+1+random.nextInt(64);
                boolean blocked=varied.posX/16>=x0&&varied.posX/16<=x1&&varied.posZ/16>=z0&&varied.posZ/16<=z1
                        &&(long)varied.posY+16>(long)low-1&&varied.posY<(long)high+1;
                if(view.claritas$occlusionVolumeReady(x0,x1,z0,z1,low,high)==blocked)throw new AssertionError("Batch changed native admission");
            }
        }finally{view.claritas$endOcclusionBatch();}
        varied.posX=varied.posZ=varied.posY=0;
        if(view.claritas$occlusionVolumeReady(-1,1,-1,1,0,16))throw new AssertionError("Finished batch hid later dirty section");
        System.out.println("PASS: 100000 independent column/prism cases; buried hill face and vertical neighbors protected; 10000 batched queries match direct scans and retire immediately");
    }
}

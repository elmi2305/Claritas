package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.util.*;

/** Exercise the real maintenance scheduler with byte-for-byte transfers and no GL context. */
public class LodPageMoveCheck {
    static Object unsafe;static Method allocate;
    static void require(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    static void set(Object object,String name,Object value)throws Exception{Field f=LodGpu.class.getDeclaredField(name);f.setAccessible(true);f.set(object,value);}
    static int integer(Object object,String name)throws Exception{Field f=LodGpu.class.getDeclaredField(name);f.setAccessible(true);return f.getInt(object);}
    static Object get(Object object,String name)throws Exception{Field f=LodGpu.class.getDeclaredField(name);f.setAccessible(true);return f.get(object);}
    public static void main(String[] args)throws Exception{
        LodTile t=new LodTile(0,0,0);t.gpuPage=0;t.gpuFirstVertex=0;t.gpuVertexCount=8;
        LodPageRanges a=new LodPageRanges(32),b=new LodPageRanges(32);a.allocate(8);
        require(!LodPageMove.move(t,0,a,1,b,(s,sf,d,df,n)->false),"Failed copy published");
        require(t.gpuPage==0&&t.gpuFirstVertex==0&&a.used()==8&&b.used()==0,"Failed-copy rollback lost storage");
        try{LodPageMove.move(t,0,a,1,b,(s,sf,d,df,n)->{throw new IllegalStateException("injected");});throw new AssertionError("Copy exception swallowed");}
        catch(IllegalStateException expected){require(b.used()==0&&a.used()==8&&t.gpuPage==0,"Exception rollback lost mesh");}
        b.allocate(32);require(!LodPageMove.move(t,0,a,1,b,(s,sf,d,df,n)->{throw new AssertionError("Copied without a destination");}),"Full destination admitted");
        b.release(0,32);require(LodPageMove.move(t,0,a,1,b,(s,sf,d,df,n)->true),"Valid transfer failed");
        require(a.used()==0&&b.used()==8&&t.gpuPage==1,"Successful address not published");

        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        LodGpu gpu=(LodGpu)allocate.invoke(unsafe,LodGpu.class);
        ArrayList<LodGpu.Page> pages=new ArrayList<>();ArrayList<LodTile> resident=new ArrayList<>();
        byte[][] bytes=new byte[36][];Map<LodTile,byte[]> expected=new IdentityHashMap<>();
        Random random=new Random(0xEAAC0A7EL);
        for(int page=0;page<36;page++){
            LodGpu.Page p=new LodGpu.Page(page,4096,0,0);pages.add(p);bytes[page]=new byte[4096*24];
            for(int mesh=0;mesh<8;mesh++){
                LodTile tile=new LodTile(0,page*8+mesh,0);tile.gpuPage=page;tile.gpuFirstVertex=p.ranges.allocate(64);tile.gpuVertexCount=64;
                tile.gpuLayoutRevision=7;tile.meshMinY=12;tile.meshMaxY=80;
                byte[] data=new byte[64*24];random.nextBytes(data);expected.put(tile,data);
                System.arraycopy(data,0,bytes[page],tile.gpuFirstVertex*24,data.length);
                tile.gpuResidentIndex=resident.size();resident.add(tile);
            }
        }
        set(gpu,"pages",pages);set(gpu,"resident",resident);set(gpu,"drawState",new LodGpuDrawState());set(gpu,"optimize",true);set(gpu,"packingBlocked",new BitSet());set(gpu,"packingRevision",-1L);
        set(gpu,"capacity",36*4096);set(gpu,"used",36*8*64);
        LodGpuDrawState drawState=(LodGpuDrawState)get(gpu,"drawState");
        for(LodTile tile:resident)drawState.assign(tile,null);
        final int[] transfers={0};
        set(gpu,"pageTransfer",(LodPageMove.Transfer)(source,sf,target,tf,count)->{
            require(source!=target&&count*24<=4<<20,"Unbounded or aliased copy");
            System.arraycopy(bytes[source],sf*24,bytes[target],tf*24,count*24);++transfers[0];return true;
        });
        for(int call=0;call<10000&&gpu.pageCount()>6;call++){
            long previous=gpu.pageMoves;gpu.maintain(System.nanoTime()+20_000_000L);
            require(gpu.pageMoves-previous<=1,"More than one mesh moved in one allowance");
        }
        require(gpu.pageCount()==6&&gpu.pagesReleased==30,"Sparse pages failed to retire");
        require(integer(gpu,"used")==36*8*64&&integer(gpu,"capacity")==6*4096,"Maintenance changed live geometry or retained empty capacity");
        require(resident.size()==288&&transfers[0]==gpu.pageMoves&&gpu.pageMoveFailures==0,"Resident membership/counters changed");
        require(drawState.geometryRevision==gpu.pageMoves,"Actual visible page moves did not invalidate draw dependencies");
        for(LodTile tile:resident){
            require(Arrays.equals(expected.get(tile),Arrays.copyOfRange(bytes[tile.gpuPage],tile.gpuFirstVertex*24,(tile.gpuFirstVertex+tile.gpuVertexCount)*24)),"Moved vertex bytes corrupted");
            require(tile.gpuLayoutRevision==7&&tile.meshMinY==12&&tile.meshMaxY==80,"Move changed mesh geometry/bounds");
        }
        // External uploads/releases invalidate the retained resident iterator.
        LodTile released=resident.iterator().next();gpu.release(released);expected.remove(released);
        for(int i=0;i<100;i++)gpu.maintain(System.nanoTime()+20_000_000L);
        require(integer(gpu,"used")==36*8*64-64,"External release broke residency accounting");
        long moves=gpu.pageMoves;gpu.maintain(System.nanoTime()-1);require(gpu.pageMoves==moves,"Expired allowance still copied");
        System.out.println("PASS: failed/full/throwing transfer rollback; real bounded maintenance packs 36 sparse pages into 6, preserves all 288 mesh payloads and survives external release");
    }
}

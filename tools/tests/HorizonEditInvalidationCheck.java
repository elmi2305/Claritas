package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;
import net.minecraft.src.Chunk;

/** Actual invalidation predicate: only a hole in the proven opaque volume invalidates geometry. */
public class HorizonEditInvalidationCheck {
    static void set(Object target,String name,Object value)throws Exception{Field f=LodManager.class.getDeclaredField(name);f.setAccessible(true);f.set(target,value);}
    static long count(Object target,String name)throws Exception{Field f=LodManager.class.getDeclaredField(name);f.setAccessible(true);return f.getLong(target);}
    @SuppressWarnings({"rawtypes","unchecked"})
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        Object unsafe=f.get(null);LodManager manager=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(unsafe,LodManager.class);
        f=LodManager.class.getDeclaredField("instance");f.setAccessible(true);Object previous=f.get(null);f.set(null,manager);
        try{
            long key=LodMath.chunkKey(-1,2);LodLongMap proofs=new LodLongMap();set(manager,"horizonProofs",proofs);
            set(manager,"dirtyClientChunks",new LinkedHashSet<Long>());set(manager,"clientSurfaceBottom",new LodLongMap<short[]>());set(manager,"camY",68d);
            set(manager,"clientSampleCache",new LodClientSampleCache(4096));
            set(manager,"horizon",new TerrainHorizon());
            Class<?> type=Class.forName("makamys.neodymium.lod.LodManager$HorizonProof");
            Constructor<?> ctor=type.getDeclaredConstructor(Chunk.class,long.class,int.class,int.class,int[].class);ctor.setAccessible(true);
            int[] tops=new int[LodSolidPatches.COUNT];Arrays.fill(tops,90);Object proof=ctor.newInstance(null,1L,1,60,tops);proofs.put(key,proof);
            Method reusable=LodManager.class.getDeclaredMethod("reusableHorizonProof",type,Chunk.class,long.class,int.class);reusable.setAccessible(true);
            if(!(boolean)reusable.invoke(null,proof,null,1L,60))throw new AssertionError("Unchanged scanned opaque volume was not reusable");
            Object otherChunk=u.getMethod("allocateInstance",Class.class).invoke(unsafe,Chunk.class);
            if((boolean)reusable.invoke(null,proof,otherChunk,1L,60)||(boolean)reusable.invoke(null,proof,null,2L,60)||(boolean)reusable.invoke(null,proof,null,1L,61))
                throw new AssertionError("Replacement chunk, received revision or changed vertical scan reused a proof");
            Method edit=LodManager.class.getDeclaredMethod("invalidateHorizonBlock",long.class,int.class,int.class,int.class,boolean.class);edit.setAccessible(true);
            for(int i=0;i<10000;++i)edit.invoke(manager,key,3,70,5,false);
            edit.invoke(manager,key,3,95,5,true);edit.invoke(manager,key,3,59,5,true);
            if(proofs.get(key)!=proof||count(manager,"horizonInvalidationEvents")!=0||count(manager,"horizonPolicyRevision")!=0)
                throw new AssertionError("A retained opaque volume was invalidated");
            edit.invoke(manager,key,3,70,5,true);
            if(proofs.get(key)!=null||count(manager,"horizonInvalidationEvents")!=1||count(manager,"horizonPolicyRevision")!=1)
                throw new AssertionError("A real hole did not invalidate the horizon immediately");
            proofs.put(key,proof);LodManager.markClientChunkDirty(-1,2);
            if(proofs.get(key)!=null||count(manager,"horizonInvalidationEvents")!=2)throw new AssertionError("Unknown chunk replacement retained proof");
            System.out.println("PASS: 10000 opacity-preserving changes and outside-volume removals retain proof; inside-volume hole and unknown packet replacement invalidate immediately");
        }finally{f.set(null,previous);}
    }
}

package makamys.neodymium.mixin.lod;

import java.lang.reflect.*;
import makamys.neodymium.config.Config;
import makamys.neodymium.lod.LodManager;
import makamys.neodymium.lod.LodFluidEdge;
import net.minecraft.src.*;

/** Exercise the actual material policy for water/lava, all six faces and real ChunkCache missing-data cases. */
public class FluidEdgeLodCheck {
    static class Access extends ChunkCache {
        Material value;int calls;
        Access(){super(null,0,0,0,0,0,0,0);}
        @Override public Material getBlockMaterial(int x,int y,int z){++calls;return value;}
    }
    static Object unsafe;static Method allocate;
    static <T>T blank(Class<T> type)throws Exception{return type.cast(allocate.invoke(unsafe,type));}
    static void field(Object o,Class<?> type,String name,Object value)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);f.set(o,value);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field uf=u.getDeclaredField("theUnsafe");uf.setAccessible(true);unsafe=uf.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        Field instance=LodManager.class.getDeclaredField("instance");instance.setAccessible(true);Object previous=instance.get(null);boolean enabled=Config.lodEnabled;
        Access access=blank(Access.class);access.chunkX=access.chunkZ=-1;
        access.chunkArray=new Chunk[1][1];
        try{
            Config.lodEnabled=true;instance.set(null,blank(LodManager.class));
            int cases=0;
            for(Material own:new Material[]{Material.water,Material.lava})for(Material neighbor:new Material[]{Material.air,Material.water,Material.lava,Material.ice,Material.rock}){
                access.value=neighbor;
                for(int side=0;side<6;++side){
                    for(boolean active:new boolean[]{false,true}){Config.lodEnabled=active;int before=access.calls;
                        Material actual=LodFluidEdge.material(access,-1,64,-1,side,own);
                        boolean hidden=active&&side>=2;
                        if(actual!=(hidden?own:neighbor)||access.calls-before!=(hidden?0:1))throw new AssertionError("Missing-data material policy changed");++cases;
                    }
                }
            }
            Config.lodEnabled=true;access.value=Material.air;
            Chunk partial=blank(Chunk.class);ExtendedBlockStorage[] storage=new ExtendedBlockStorage[16];
            field(partial,Chunk.class,"storageArrays",storage);access.chunkArray[0][0]=partial;
            if(LodFluidEdge.material(access,-1,64,-1,2,Material.water)!=Material.water)throw new AssertionError("Unfilled chunk lost side-wall guard");
            storage[0]=blank(ExtendedBlockStorage.class);
            if(LodFluidEdge.material(access,-1,64,-1,2,Material.water)!=Material.air)throw new AssertionError("Populated chunk side was hidden");
            // Out-of-cache coordinates and unknown cache membership must preserve the original query.
            for(int x:new int[]{-17,0,16})if(LodFluidEdge.material(access,x,64,-1,2,Material.water)!=Material.air)throw new AssertionError("Unknown region erased a side");
            access.chunkArray=null;if(LodFluidEdge.material(access,-1,64,-1,2,Material.water)!=Material.air)throw new AssertionError("Missing cache metadata changed rendering");
            System.out.println("PASS: "+cases+" actual water/lava material-policy cases; top/bottom, disabled LOD and unknown cache bounds preserve material queries; hidden side performs no query or callback allocation");
        }finally{Config.lodEnabled=enabled;instance.set(null,previous);}
    }
}

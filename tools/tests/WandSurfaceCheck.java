package makamys.neodymium.item;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import net.fabricmc.loader.impl.launch.FabricLauncher;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.minecraft.src.Block;
import net.minecraft.src.Chunk;
import net.minecraft.src.ExtendedBlockStorage;

/** The same local column is land, water, or void in independent unsigned/signed chunks.
 * No player world or save on disk is needed. */
public final class WandSurfaceCheck {
    static void place(Chunk c,int x,int y,int z,int id){
        ExtendedBlockStorage[] a=c.getBlockStorageArray();
        if(a[y>>4]==null)a[y>>4]=new ExtendedBlockStorage((y>>4)*16,true);
        a[y>>4].setExtBlockID(x,y&15,z,id);
    }
    static void check(Chunk c,int x,int z,int expected){
        int actual=TeleportWand.ServerActions.surfaceHeight(c,c.xPosition*16+x,c.zPosition*16+z);
        if(actual!=expected)throw new AssertionError("surface: expected "+expected+", got "+actual);
    }
    public static void main(String[] args)throws Exception{
        Field f=FabricLauncherBase.class.getDeclaredField("launcher");f.setAccessible(true);
        f.set(null,Proxy.newProxyInstance(FabricLauncher.class.getClassLoader(),new Class<?>[]{FabricLauncher.class},(p,m,v)->{
            if(m.getName().equals("getEnvironmentType"))return net.fabricmc.api.EnvType.SERVER;
            throw new UnsupportedOperationException(m.toString());}));
        Chunk origin=new Chunk(null,0,0),far=new Chunk(null,380072,-304001),water=new Chunk(null,-67121,78003);
        place(origin,2,62,7,Block.stone.blockID);place(far,2,174,7,Block.stone.blockID);
        place(far,3,177,7,Block.stone.blockID);place(water,2,49,7,Block.stone.blockID);
        place(water,2,67,7,9);place(water,3,0,7,Block.bedrock.blockID);
        check(origin,2,7,62);check(far,2,7,174);check(far,3,7,177);
        check(water,2,7,67);check(water,3,7,0);check(water,2,8,-1);
        System.out.println("PASS: origin, distant signed columns, water, Y0 and empty-column wand heights");
    }
}

package makamys.neodymium.lod;

import net.minecraft.src.*;

/** Material-query policy used by the native fluid side renderer. */
public final class LodFluidEdge {
    public static Material material(IBlockAccess access,int x,int y,int z,int side,Material own){
        if(side>=2&&LodManager.isActive()&&LodManager.isChunkWithoutData(access,x,z))return own;
        return access.getBlockMaterial(x,y,z);
    }
    private LodFluidEdge(){}
}

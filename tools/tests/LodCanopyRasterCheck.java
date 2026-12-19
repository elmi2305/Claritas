package makamys.neodymium.lod;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Random;
import net.minecraft.src.BiomeGenBase;

/** The raster must visit the same crowns in the same tie-breaking order as each column. */
public class LodCanopyRasterCheck {
    public static void main(String[] args) throws Throwable {
        LodMeshHeightSnapshotCheck.initializeBlocks();
        MethodHandles.Lookup lookup=MethodHandles.privateLookupIn(LodDecorator.class,MethodHandles.lookup());
        MethodHandle raster=lookup.findStatic(LodDecorator.class,"rasterCanopies",
                MethodType.methodType(long[].class,BiomeGenBase.class,int.class,int.class));
        MethodHandle column=lookup.findStatic(LodDecorator.class,"canopyAt",
                MethodType.methodType(long.class,BiomeGenBase.class,int.class,int.class));
        Random random=new Random(0x6c6f6463616e6f70L);
        long checked=0,withTrunk=0,overlapping=0;
        for (BiomeGenBase biome:BiomeGenBase.biomeList) {
            if (biome==null) continue;
            for (int chunk=0;chunk<256;++chunk) {
                int x=coordinate(random,chunk),z=coordinate(random,chunk/2);
                long[] packed=(long[])raster.invokeExact(biome,x,z);
                for (int dz=0;dz<16;++dz) for (int dx=0;dx<16;++dx) {
                    long want=(long)column.invokeExact(biome,x+dx,z+dz);
                    if (packed[dz*16+dx]!=want)
                        throw new AssertionError("Canopy mismatch at "+(x+dx)+","+(z+dz)+" biome "+biome.biomeID);
                    if ((want&65536)!=0) ++withTrunk;
                    if ((want>>>32)>0) ++overlapping;
                    ++checked;
                }
            }
        }
        if (withTrunk<1000 || overlapping<1000) throw new AssertionError("Insufficient trunk or overlap cases");
        System.out.println("PASS: "+checked+" canopy columns, "+withTrunk+" trunks and "+overlapping+" overlapping crowns");
    }

    private static int coordinate(Random random,int test) {
        if (test<20) return (test-10)*16;
        if (test<40) return 30_000_000-(test-19)*16;
        if (test<60) return -30_000_000+(test-39)*16;
        return (random.nextInt(3_750_000)-1_875_000)*16;
    }
}

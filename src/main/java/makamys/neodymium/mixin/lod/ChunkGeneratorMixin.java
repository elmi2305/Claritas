package makamys.neodymium.mixin.lod;

import makamys.neodymium.lod.LodHooks;
import makamys.neodymium.lod.LodDensityNoise;
import net.minecraft.src.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(ChunkProviderGenerate.class)
public abstract class ChunkGeneratorMixin implements LodHooks.Generator {
    @Shadow private World worldObj;
    @Shadow private double[] noiseArray, stoneNoise;
    @Shadow private BiomeGenBase[] biomesForGeneration;
    @Shadow private NoiseGeneratorOctaves noiseGen4;
    @Shadow private NoiseGeneratorOctaves noiseGen1,noiseGen2,noiseGen3;
    @Shadow public NoiseGeneratorOctaves noiseGen6;
    @Shadow private java.util.Random rand;
    @Shadow protected abstract double[] initializeNoiseField(double[] data,int x,int y,int z,int w,int h,int d);
    @Unique private WorldChunkManager lodBiomeManager;
    @Unique private final double[] lodDensityColumn = new double[17];
    @Unique private BiomeGenBase[] lodPointBiome;
    @Unique private makamys.neodymium.lod.LodNoiseModel lodGpuModel;
    @Unique private LodDensityNoise[] lodDensityFields;

    @ModifyVariable(method = "initializeNoiseField", at = @At("HEAD"), argsOnly = true)
    private double[] claritas$resize(double[] input, double[] unused, int x, int y, int z, int width, int height, int depth) {
        return input != null && input.length < width * height * depth ? null : input;
    }

    public void setLodBiomeManager(WorldChunkManager manager) { lodBiomeManager = manager; }
    public void setLodSeed(long seed) { rand.setSeed(seed); }

    @Redirect(method = "initializeNoiseField", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/src/NoiseGeneratorOctaves;generateNoiseOctaves([DIIIIIIDDD)[D"))
    private double[] claritas$isolatedDensityField(NoiseGeneratorOctaves noise, double[] values, int x, int y, int z,
            int width, int height, int depth, double scaleX, double scaleY, double scaleZ) {
        // Only the renderer's isolated seed generator owns reusable field state.
        int slot = noise == noiseGen1 ? 0 : noise == noiseGen2 ? 1 : noise == noiseGen3 ? 2 : -1;
        if (lodBiomeManager != null && slot >= 0 && y == 0 && width == 5 && height == 17 && depth == 5
                && scaleX == scaleZ) {
            if (lodDensityFields == null) lodDensityFields = new LodDensityNoise[3];
            LodDensityNoise field = lodDensityFields[slot];
            if (field == null) {
                field = new LodDensityNoise(noise, scaleX, scaleY);
                lodDensityFields[slot] = field;
            }
            return field.fill(values, x, z);
        }
        return noise.generateNoiseOctaves(values, x, y, z, width, height, depth, scaleX, scaleY, scaleZ);
    }

    @Redirect(method = "generateTerrain", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/src/World;getWorldChunkManager()Lnet/minecraft/src/WorldChunkManager;"))
    private WorldChunkManager claritas$terrainBiomes(World world) {
        return lodBiomeManager != null ? lodBiomeManager : world.getWorldChunkManager();
    }

    public makamys.neodymium.lod.LodNoiseModel lodNoiseModel(long seed){
        if(lodGpuModel==null)lodGpuModel=new makamys.neodymium.lod.LodNoiseModel(noiseGen1,noiseGen2,noiseGen3,noiseGen6,seed);
        return lodGpuModel;
    }

    public NoiseGeneratorOctaves lodStoneNoise(){
        return noiseGen4;
    }

    public makamys.neodymium.lod.LodSparseTerrain prepareLodSparseTerrain(int cx,int cz,int level,long seed){
        return new makamys.neodymium.lod.LodSparseTerrain(lodBiomeManager!=null?lodBiomeManager:worldObj.getWorldChunkManager(),lodNoiseModel(seed),cx,cz,level);
    }

    public makamys.neodymium.lod.LodSample sampleLodSparseSurface(int cx,int cz,int level) {
        WorldChunkManager manager=lodBiomeManager!=null?lodBiomeManager:worldObj.getWorldChunkManager();
        makamys.neodymium.lod.LodSample s=makamys.neodymium.lod.LodSample.borrowSparse(cx,cz);
        s.minLevel=level;
        int step=1<<level;
        if(level==2){
            biomesForGeneration=manager.getBiomesForGeneration(biomesForGeneration,cx*4-2,cz*4-2,10,10);
            noiseArray=initializeNoiseField(noiseArray,cx*4,0,cz*4,5,17,5);
        }
        for(int z=0;z<16;z+=step)for(int x=0;x<16;x+=step) {
            int px=cx*16+x+step/2,pz=cz*16+z+step/2;
            int gx=px>>2,gz=pz>>2;
            // These cell centers lie on the original four-block density lattice. One
            // vertical column replaces the full 5x17x5 chunk field; biome smoothing
            // and all octaves still use absolute world coordinates and the same seed.
            if(level!=2){
                biomesForGeneration=manager.getBiomesForGeneration(biomesForGeneration,gx-2,gz-2,6,6);
                noiseArray=initializeNoiseField(noiseArray,gx,0,gz,1,17,1);
            }
            double[] column=lodDensityColumn;
            for(int y=0;y<=16;++y) {
                if(level!=2)column[y]=noiseArray[y];
                else {
                    int ix=x>>2,iz=z>>2;
                    column[y]=(noiseArray[(ix*5+iz)*17+y]+noiseArray[((ix+1)*5+iz)*17+y]
                            +noiseArray[(ix*5+iz+1)*17+y]+noiseArray[((ix+1)*5+iz+1)*17+y])*.25;
                }
            }
            int top=0;
            outer:for(int y=15;y>=0;--y)for(int sy=7;sy>=0;--sy)
                if(column[y]+(column[y+1]-column[y])*sy*.125>0){top=y*8+sy;break outer;}
            // A point query must not allocate/cache 256 biomes for every far chunk.
            lodPointBiome=manager.getBiomeGenAt(lodPointBiome,px,pz,1,1,false);
            BiomeGenBase b=lodPointBiome[0];
            int h=top+1,id=h<=62?Block.waterStill.blockID:b.topBlock,meta=h<=62?0:b.topBlockMetadata;
            if(id==0){id=b.fillerBlock;meta=b.fillerBlockMetadata;--h;}
            int depth=Math.max(0,63-h);if(depth>0)h=63;
            for(int zz=z;zz<z+step;++zz)for(int xx=x;xx<x+step;++xx) {
                int i=zz*16+xx;s.biome[i]=(byte)b.biomeID;
                s.height[i]=s.groundHeight[i]=(short)h;s.block[i]=s.sideBlock[i]=s.groundBlock[i]=(short)id;
                s.meta[i]=s.sideMeta[i]=s.groundMeta[i]=(byte)meta;
                s.depth[i]=(byte)depth;s.floorBlock[i]=(short)b.fillerBlock;s.floorMeta[i]=b.fillerBlockMetadata;
            }
        }
        return s;
    }

    public boolean sampleLodTerrainTop(int cx,int cz,short[] heights,byte[] biomes,boolean[] thin) {
        biomesForGeneration=worldObj.getWorldChunkManager().getBiomesForGeneration(biomesForGeneration,cx*4-2,cz*4-2,10,10);
        noiseArray=initializeNoiseField(noiseArray,cx*4,0,cz*4,5,17,5);
        stoneNoise=noiseGen4.generateNoiseOctaves(stoneNoise,cx*16,cz*16,0,16,16,1,0.0625,0.0625,0.0625);
        biomesForGeneration=worldObj.getWorldChunkManager().loadBlockGeneratorData(biomesForGeneration,cx*16,cz*16,16,16);
        double[] density=new double[17];
        for(int z=0;z<16;++z)for(int x=0;x<16;++x) {
            int i=z*16+x,gx=x>>2,gz=z>>2;
            for(int y=0;y<=16;++y) {
                double a=noiseArray[(gx*5+gz)*17+y],b=noiseArray[(gx*5+gz+1)*17+y];
                double ax=(noiseArray[((gx+1)*5+gz)*17+y]-a)*0.25;
                double bx=(noiseArray[((gx+1)*5+gz+1)*17+y]-b)*0.25;
                for(int k=0;k<(x&3);++k){a+=ax;b+=bx;}
                double dz=(b-a)*0.25;
                for(int k=0;k<(z&3);++k)a+=dz;
                density[y]=a;
            }
            int top=-1;
            outer:for(int y=15;y>=0;--y) {
                if(Math.max(density[y],density[y+1])<=-1e-9)continue;
                double step=(density[y+1]-density[y])*0.125;
                for(int sy=7;sy>=0;--sy) {
                    double d=density[y]+step*sy;
                    // Different interpolation order must not change a near-zero sign.
                    if(Math.abs(d)<1e-9)return false;
                    if(d>0){top=y*8+sy;break outer;}
                }
            }
            if(top<=5)return false; // Bedrock RNG can affect the visible surface.
            double thickness=stoneNoise[z+x*16]/3.0+3.0;
            if(thickness>=0.75 && thickness<1.0)return false;
            thin[i]=thickness<1.0;
            BiomeGenBase biome=biomesForGeneration[i];
            if((thin[i] || biome.topBlock==0) && top>=62) {
                if(top==62)return false; // Water/ice replaces the top stone at sea level.
                int below=top-1;
                double d=density[below>>3]+(density[(below>>3)+1]-density[below>>3])*(below&7)*0.125;
                if(d<=1e-9)return false; // An isolated overhang needs a second full surface scan.
            }
            heights[i]=(short)(top+1);
            biomes[i]=(byte)biome.biomeID;
        }
        return true;
    }

}

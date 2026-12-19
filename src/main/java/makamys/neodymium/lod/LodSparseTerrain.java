package makamys.neodymium.lod;

import java.util.Objects;
import net.minecraft.src.*;

/** A worker-owned biome snapshot and cheap final surface reduction for asynchronous GPU noise. */
public final class LodSparseTerrain implements LodGpuNoise.ColumnBatch {
    static final float[] WEIGHT=new float[25];
    static {for(int x=-2;x<=2;++x)for(int z=-2;z<=2;++z)WEIGHT[x+2+(z+2)*5]=10f/MathHelper.sqrt_float(x*x+z*z+.2f);}
    private static final ThreadLocal<Scratch> SCRATCH=ThreadLocal.withInitial(Scratch::new);
    private static final class Scratch {
        final BiomeGenBase[] biomes=new BiomeGenBase[10*10];
        final double[] density=new double[25*17];
        final double[] column=new double[17];
    }
    final LodNoiseModel model;
    final int cx,cz,level,columns;
    final int[] originX,originZ,localX,localZ;
    private final float[] base,variation;
    private final BiomeGenBase[] points;

    public LodSparseTerrain(WorldChunkManager manager,LodNoiseModel model,int cx,int cz,int level){
        if(level<2||level>4)throw new IllegalArgumentException("Sparse GPU level "+level);
        this.model=model;this.cx=cx;this.cz=cz;this.level=level;
        int step=1<<level,edge=16/step;
        columns=level==2?25:edge*edge;
        originX=new int[columns];originZ=new int[columns];localX=new int[columns];localZ=new int[columns];
        base=new float[columns];variation=new float[columns];points=new BiomeGenBase[edge*edge];
        // Preparation copies the needed values into this request before returning.
        BiomeGenBase[] biomes=SCRATCH.get().biomes;LodBiomePoint point=model.biomePoint;
        if(level==3)biomes=manager.getBiomesForGeneration(biomes,cx*4-1,cz*4-1,8,8);
        if(level==2){
            biomes=manager.getBiomesForGeneration(biomes,cx*4-2,cz*4-2,10,10);
            for(int x=0;x<5;++x)for(int z=0;z<5;++z){
                int i=x*5+z;originX[i]=cx*4;originZ[i]=cz*4;localX[i]=x;localZ[i]=z;smooth(i,biomes,10,x,z);
            }
        }
        int index=0;
        for(int z=0;z<16;z+=step)for(int x=0;x<16;x+=step){
            int px=cx*16+x+step/2,pz=cz*16+z+step/2;
            if(level!=2){
                int gx=px>>2,gz=pz>>2;originX[index]=gx;originZ[index]=gz;
                // The four level-3 points have overlapping 6x6 windows. Read
                // their exact union once; noise origins/arithmetic stay intact.
                if(level==3)smooth(index,biomes,8,x>>2,z>>2);
                else {biomes=manager.getBiomesForGeneration(biomes,gx-2,gz-2,6,6);smooth(index,biomes,6,0,0);}
            }
            points[index]=level==2?point.at(biomes,10,cx*4-2,cz*4-2,px,pz)
                    :level==3?point.at(biomes,8,cx*4-1,cz*4-1,px,pz)
                    :point.at(biomes,6,originX[index]-2,originZ[index]-2,px,pz);++index;
        }
    }
    @Override public LodNoiseModel model(){return model;}
    @Override public int columns(){return columns;}
    @Override public void writeInputs(java.nio.ByteBuffer upload){
        for(int col=0;col<columns;++col)
            upload.putInt(originX[col]).putInt(originZ[col]).putInt(localX[col]).putInt(localZ[col]);
    }
    private void smooth(int index,BiomeGenBase[] biomes,int stride,int x,int z){
        float v=0,b=0,total=0;BiomeGenBase center=biomes[x+2+(z+2)*stride];
        for(int dx=-2;dx<=2;++dx)for(int dz=-2;dz<=2;++dz){
            BiomeGenBase neighbor=biomes[x+dx+2+(z+dz+2)*stride];
            float weight=WEIGHT[dx+2+(dz+2)*5]/(neighbor.minHeight+2f);
            if(neighbor.minHeight>center.minHeight)weight/=2f;
            v+=neighbor.maxHeight*weight;b+=neighbor.minHeight*weight;total+=weight;
        }
        v/=total;b/=total;variation[index]=v*.9f+.1f;base[index]=(b*4f-1f)/8f;
    }
    /** Qualification oracle only. Normal GPU requests do not evaluate CPU octaves. */
    public double[] referenceNoise(){
        double[] result=new double[columns*52];
        for(int field=0;field<(level==2?1:columns);++field)for(int group=0;group<4;++group){
            int edge=level==2?5:1,height=group==3?1:17;
            double[] noise=model.generators[group].generateNoiseOctaves(null,originX[field],group==3?10:0,originZ[field],edge,height,edge,
                    LodNoiseModel.scale(group,false),LodNoiseModel.scale(group,true),LodNoiseModel.scale(group,false));
            for(int col=0;col<edge*edge;++col)System.arraycopy(noise,col*height,result,((level==2?col:field)*52)+(group==3?51:group*17),height);
        }
        return result;
    }
    public LodSample finish(double[] noise){
        if(noise.length!=columns*52)throw new IllegalArgumentException("Noise field size");
        return finish(noise,0);
    }

    LodSample finish(double[] noise, int offset){
        Objects.checkFromIndexSize(offset,columns*52,noise.length);
        Scratch workspace=SCRATCH.get();
        double[] density=workspace.density,column=workspace.column;
        for(int i=0;i<columns;++i){
            int field=offset+i*52;
            double depth=noise[field+51]/8000;
            if(depth<0)depth=-depth*.3;
            depth=depth*3-2;
            if(depth<0){depth/=2;if(depth< -1)depth=-1;depth/=1.4;depth/=2;}
            else {if(depth>1)depth=1;depth/=8;}
            for(int y=0;y<17;++y){
                double b=base[i];b+=depth*.2;b=b*17/16;
                double mid=17/2.0+b*4;
                double vertical=(y-mid)*12*128/128/variation[i];if(vertical<0)vertical*=4;
                double lo=noise[field+y]/512,hi=noise[field+17+y]/512,mix=(noise[field+34+y]/10+1)/2;
                double value=mix<0?lo:mix>1?hi:lo+(hi-lo)*mix;value-=vertical;
                if(y>13){double fade=(float)(y-13)/3f;value=value*(1-fade)+ -10*fade;}
                density[i*17+y]=value;
            }
        }
        LodSample sample=LodSample.borrowSparse(cx,cz);sample.minLevel=level;
        int point=0,step=1<<level;
        for(int z=0;z<16;z+=step)for(int x=0;x<16;x+=step){
            for(int y=0;y<17;++y){
                if(level!=2)column[y]=density[point*17+y];
                else {int ix=x>>2,iz=z>>2;column[y]=(density[(ix*5+iz)*17+y]+density[((ix+1)*5+iz)*17+y]
                        +density[(ix*5+iz+1)*17+y]+density[((ix+1)*5+iz+1)*17+y])*.25;}
            }
            int top=0;
            outer:for(int y=15;y>=0;--y)for(int sy=7;sy>=0;--sy)
                if(column[y]+(column[y+1]-column[y])*sy*.125>0){top=y*8+sy;break outer;}
            BiomeGenBase biome=points[point++];
            int h=top+1,id=h<=62?Block.waterStill.blockID:biome.topBlock,meta=h<=62?0:biome.topBlockMetadata;
            if(id==0){id=biome.fillerBlock;meta=biome.fillerBlockMetadata;--h;}
            int depth=Math.max(0,63-h);if(depth>0)h=63;
            for(int zz=z;zz<z+step;++zz)for(int xx=x;xx<x+step;++xx){
                int i=zz*16+xx;sample.biome[i]=(byte)biome.biomeID;
                sample.height[i]=sample.groundHeight[i]=(short)h;sample.block[i]=sample.sideBlock[i]=sample.groundBlock[i]=(short)id;
                sample.meta[i]=sample.sideMeta[i]=sample.groundMeta[i]=(byte)meta;
                sample.depth[i]=(byte)depth;sample.floorBlock[i]=(short)biome.fillerBlock;sample.floorMeta[i]=biome.fillerBlockMetadata;
            }
        }
        return sample;
    }
}

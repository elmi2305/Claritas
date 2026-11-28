package makamys.neodymium.lod;

import net.minecraft.src.BiomeGenBase;

/** The final Voronoi point of our isolated vanilla biome manager, reusing its density-biome window. */
final class LodBiomePoint {
    private static final long MULTIPLIER=6364136223846793005L,ADDEND=1442695040888963407L;
    private final long worldSeed;
    LodBiomePoint(long seed){
        long base=10;for(int i=0;i<3;++i){base*=base*MULTIPLIER+ADDEND;base+=10;}
        long world=seed;for(int i=0;i<3;++i){world*=world*MULTIPLIER+ADDEND;world+=base;}worldSeed=world;
    }
    private long corner(int x,int z){
        long state=worldSeed;
        state*=state*MULTIPLIER+ADDEND;state+=x;
        state*=state*MULTIPLIER+ADDEND;state+=z;
        state*=state*MULTIPLIER+ADDEND;state+=x;
        state*=state*MULTIPLIER+ADDEND;state+=z;return state;
    }
    private static int value(long state){int n=(int)((state>>24)%1024);return n<0?n+1024:n;}
    private double distance(int x,int z,int localX,int localZ,int dx,int dz){
        long state=corner(x,z);double jx=(value(state)/1024.0-.5)*3.6+dx;
        state*=state*MULTIPLIER+ADDEND;state+=worldSeed;double jz=(value(state)/1024.0-.5)*3.6+dz;
        double a=localZ-jz,b=localX-jx;return a*a+b*b;
    }
    BiomeGenBase at(BiomeGenBase[] biomes,int stride,int originX,int originZ,int px,int pz){
        int x=(px-2)>>2,z=(pz-2)>>2,lx=(px-2)&3,lz=(pz-2)&3;
        double a=distance(x<<2,z<<2,lx,lz,0,0),b=distance((x+1)<<2,z<<2,lx,lz,4,0);
        double c=distance(x<<2,(z+1)<<2,lx,lz,0,4),d=distance((x+1)<<2,(z+1)<<2,lx,lz,4,4);
        int corner=a<b&&a<c&&a<d?0:b<a&&b<c&&b<d?1:c<a&&c<b&&c<d?2:3;
        return biomes[x-originX+(corner&1)+(z-originZ+(corner>>1))*stride];
    }
}

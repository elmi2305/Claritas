package makamys.neodymium.lod;

/** Actual opaque volumes, partitioned so a cave/low corner does not discard a whole hill. */
final class LodSolidPatches {
    static final int SIZE=4,ACROSS=16/SIZE,COUNT=ACROSS*ACROSS;
    interface Blocks { boolean opaque(int x,int y,int z); }
    /** Zero means no proof. A positive top certifies every voxel in [low,top). */
    static int[] prove(short[] ground,short[] height,int low,Blocks blocks){
        int[] tops=new int[COUNT];
        for(int pz=0;pz<ACROSS;++pz)for(int px=0;px<ACROSS;++px){
            int min=256;
            for(int z=pz*SIZE;z<(pz+1)*SIZE;++z)for(int x=px*SIZE;x<(px+1)*SIZE;++x){
                int cell=z*16+x;min=Math.min(min,Math.min(ground[cell],height[cell]));
            }
            int high=min-2;if(high<=low)continue;
            boolean solid=true;
            scan:for(int y=low;y<high;++y)for(int z=pz*SIZE;z<(pz+1)*SIZE;++z)for(int x=px*SIZE;x<(px+1)*SIZE;++x)
                if(!blocks.opaque(x,y,z)){solid=false;break scan;}
            if(solid)tops[pz*ACROSS+px]=high;
        }
        return tops;
    }
    private LodSolidPatches(){}
}

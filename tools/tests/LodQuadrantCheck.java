package makamys.neodymium.lod;

import java.util.Arrays;
import java.util.Random;
import static makamys.neodymium.lod.LodMath.*;

/** Compare the ordinary 16x16 reduction with the proven 8x8-cell path. */
public final class LodQuadrantCheck {
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}

    private static LodStore store(){
        LodStore s=new LodStore(r->r.state=LodStore.REGION_LOADED,false);
        s.maxLevel=8;return s;
    }

    private static void equal(LodTile a,LodTile b){
        check(a.key==b.key && a.known==b.known && a.exact==b.exact && a.waterCells==b.waterCells
                && a.dataVersion==b.dataVersion && a.meshInputVersion==b.meshInputVersion,"tile or version");
        check(Arrays.equals(a.height,b.height)&&Arrays.equals(a.flags,b.flags)
                &&Arrays.equals(a.color,b.color)&&Arrays.equals(a.aux,b.aux)
                &&Arrays.equals(a.topState,b.topState),"height/material");
        for(int i=0;i<256;i++)check(a.groundAt(i)==b.groundAt(i)&&a.groundColorAt(i)==b.groundColorAt(i)
                &&a.sideStateAt(i)==b.sideStateAt(i)&&a.detachedAt(i)==b.detachedAt(i)
                &&a.provStrideAt(i)==b.provStrideAt(i),"cell "+i);
    }

    private static void compareWorkerReductions(boolean raw)throws Exception{
        LodStore ordinary=store(),fast=store();
        int[] colors=new int[256],aux=new int[256],groundColor=new int[256];
        short[] top=new short[256],side=new short[256],ground=new short[256];
        java.util.concurrent.ExecutorService workers=java.util.concurrent.Executors.newFixedThreadPool(4);
        Random rng=new Random(512965);
        int count=0;
        try{
            for(int batch=0;batch<(raw?12:64);batch++){
                java.util.List<java.util.concurrent.Future<LodSparseReduction.Result>> jobs=new java.util.ArrayList<>();
                for(int k=0;k<64;k++){
                    LodSample s=LodSample.borrowSparse(k-32,batch-32);
                    s.minLevel=raw?0:3+(k&1);
                    int step=k%4<2?1<<s.minLevel:1;
                    for(int z=0;z<16;z+=step)for(int x=0;x<16;x+=step){
                        short id=(short)switch(rng.nextInt(5)){
                            case 0 -> 9;case 1 -> 18;case 2 -> 78;case 3 -> 2;default -> 1;
                        };
                        short h=(short)(id==9?63:63+rng.nextInt(26));
                        byte depth=(byte)(id==9?1+rng.nextInt(15):0);
                        for(int i=z;i<z+step;i++)for(int j=x;j<x+step;j++){
                            int p=i*16+j;
                            s.height[p]=h;s.block[p]=id;s.sideBlock[p]=id==78?2:id;
                            s.groundHeight[p]=(short)(id==18?h-5:h);
                            s.groundBlock[p]=2;s.depth[p]=depth;s.floorBlock[p]=12;
                            s.biome[p]=1;s.meta[p]=s.floorMeta[p]=s.sideMeta[p]=s.groundMeta[p]=0;
                            if(step==1&&id==18)s.trunk[p]=1;
                            if(raw&&(p+k)%29==0)s.detached[p]=DetachedSurface.pack(h+2,h+4,16,16,1);
                        }
                    }
                    jobs.add(workers.submit(()->LodSparseReduction.reduce(s)));
                }
                if(batch==0){
                    for(var job:jobs)job.get();
                    ++LodColors.version;
                }
                for(var job:jobs){
                    LodSparseReduction.Result result=job.get();
                    LodSample s=result.source;
                    int min=s.minLevel+(rng.nextInt(3)==0?2:0);
                    boolean uniform=s.minLevel==4&&s.uniformSurface(),quadrants=s.uniformQuadrants();
                    LodSparseReduction.resolve(s,colors,aux,top,side,ground,groundColor,uniform,quadrants);
                    ordinary.applySample(s,colors,aux,top,side,ground,groundColor,min,batch,uniform,quadrants);
                    if(!raw)check(!fast.applyReduction(s,2,batch,result),"promotion below actual source");
                    check(!fast.applyReduction(new LodSample(s.chunkX,s.chunkZ,0),min,batch,result),"authoritative replacement");
                    ++count;
                    if(batch==0){
                        check(!fast.applyReduction(s,min,batch,result),"atlas invalidation");
                        result=LodSparseReduction.reduce(s);
                    }
                    check(fast.applyReduction(s,min,batch,result),"missing reduction");
                    for(int l=min;l<=8;l++){
                        long key=tileKey(l,s.chunkX>>l,s.chunkZ>>l);
                        equal(ordinary.tiles.get(key),fast.tiles.get(key));
                    }
                    LodSample.recycle(s);
                }
            }
        }finally{workers.shutdownNow();}
        for(int src:new int[]{0,1,3}){
            LodSample s=new LodSample(1,-2,src);s.minLevel=4;
            check(LodSparseReduction.reduce(s)==null,"non-generator preparation");
        }
        System.out.println("PASS: "+count+" concurrent decorated worker pyramids preserve client application, source and atlas guards");
    }

    public static void main(String[] args)throws Exception{
        LodMeshHeightSnapshotCheck.initializeBlocks();
        compareWorkerReductions(false);
        compareWorkerReductions(true);
        LodStore ordinary=store(),fast=store();
        Random rng=new Random(76329);
        int[] color=new int[256],aux=new int[256],groundColor=new int[256];
        short[] top=new short[256],side=new short[256],ground=new short[256];
        int[] ids={1,2,3,9,12,18,78,79};
        LodSample probe=new LodSample(0,0,LodSample.SOURCE_GENERATED);probe.minLevel=3;
        for(int i=0;i<256;i++){
            probe.height[i]=63;check(!probe.uniformQuadrants(),"height "+i);probe.height[i]=0;
            probe.biome[i]=1;check(!probe.uniformQuadrants(),"biome");probe.biome[i]=0;
            probe.floorMeta[i]=1;check(!probe.uniformQuadrants(),"floor");probe.floorMeta[i]=0;
            probe.groundBlock[i]=3;check(!probe.uniformQuadrants(),"ground");probe.groundBlock[i]=0;
            probe.trunk[i]=1;check(!probe.uniformQuadrants(),"tree");probe.trunk[i]=0;
            probe.detached[i]=4;check(!probe.uniformQuadrants(),"detached");probe.detached[i]=0;
        }
        for(int source:new int[]{0,1,3}){
            LodSample nativeOrSaved=new LodSample(2,2,source);nativeOrSaved.minLevel=3;
            check(!nativeOrSaved.uniformQuadrants(),"non-generator");
        }
        for(int n=0;n<4096;n++){
            int x=(n&63)-32,z=(n>>6)-32;
            LodSample s=new LodSample(x,z,LodSample.SOURCE_GENERATED);
            s.minLevel=3;
            for(int k=0;k<4;k++){
                short id=(short)ids[rng.nextInt(ids.length)];
                int h=rng.nextInt(10)==0?0:60+rng.nextInt(6);
                short ga=(short)Math.max(0,h-rng.nextInt(6));
                int a=rng.nextInt(),c=rng.nextInt(),g=rng.nextInt();
                short mat=(short)(id*16+rng.nextInt(4)),fl=(short)(rng.nextInt(3)*16);
                int p=(k&1)*8+(k>>1)*128;
                for(int dz=0;dz<8;dz++)for(int dx=0;dx<8;dx++){
                    int i=p+dz*16+dx;
                    s.block[i]=id;s.meta[i]=(byte)(mat&15);s.height[i]=(short)h;
                    s.floorBlock[i]=(short)(fl>>4);s.groundHeight[i]=ga;
                    color[i]=c;aux[i]=a;groundColor[i]=g;
                    top[i]=mat;side[i]=fl;ground[i]=ga;
                }
            }
            check(s.uniformQuadrants(),"eligibility");
            ordinary.applySample(s,color,aux,top,side,ground,groundColor,3,n);
            for(int i=0;i<256;i++)if(i!=(i&136)){
                color[i]=aux[i]=groundColor[i]=-1;top[i]=side[i]=ground[i]=-1;
            }
            fast.applySample(s,color,aux,top,side,ground,groundColor,3,n,false,true);
            for(int l=3;l<=8;l++){
                long key=tileKey(l,x>>l,z>>l);
                equal(ordinary.tiles.get(key),fast.tiles.get(key));
            }
        }
        System.out.println("PASS: 4096 sparse samples, 24576 tile/version comparisons; dirty cells, trunks, detached and non-generator inputs rejected");
    }
}

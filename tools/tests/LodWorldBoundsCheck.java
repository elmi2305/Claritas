package makamys.neodymium.lod;

import java.util.Arrays;
import java.util.List;
import static makamys.neodymium.lod.LodMath.*;
import static makamys.neodymium.lod.LodWorldBounds.*;

public final class LodWorldBoundsCheck {
    private static void check(boolean ok,String message) {
        if(!ok)throw new AssertionError(message);
    }

    private static void checkRoots() {
        int level=rootLevel(LodSettings.FULL_WORLD/16),span=tileSizeBlocks(level);
        for(int center:new int[]{0,MIN,MIN+16,END-17,END-1}){
            int first=firstRoot(center,DIAGONAL,span),last=lastRoot(center,DIAGONAL,span);
            long total=0;
            for(int x=first;x<=last;++x)for(int z=first;z<=last;++z){
                long extent=area(x*(long)span,z*(long)span,span);
                check(extent>0,"Empty root admitted");
                check(distance(center,center,x*(double)span,z*(double)span,span)<=DIAGONAL,"Visible world root lost");
                total+=extent;
                long masked=0;
                for(int i=0;i<16;++i)masked+=drawArea(level,x,z,1<<i);
                check(masked==extent,"Fallback mask does not partition a clipped root");
            }
            check(total==WORLD_AREA&&farthestCorner(center,center)<=DIAGONAL,"Incomplete legal square");
        }
        check(!insideChunk(MIN_CHUNK-1,0)&&insideChunk(MIN_CHUNK,0),"Negative chunk boundary");
        check(insideChunk(0,END_CHUNK-1)&&!insideChunk(0,END_CHUNK),"Positive chunk boundary");
        check(distance(0,0,END,0,256)==Double.POSITIVE_INFINITY,"Outside root gained coverage");
        check(LodSettings.clampDistanceChunks(DIAGONAL/16,false)==DIAGONAL/16
                &&LodSettings.clampDistanceChunks(1_048_576/16,false)==LodSettings.MAX_RADIUS/16,
                "Preset persistence changed");
    }

    private static void checkSamples(int level,int signedEdge) {
        int size=tileSizeBlocks(level);
        int tile=Math.floorDiv(signedEdge,size);
        LodStore store=new LodStore(region->region.state=LodStore.REGION_LOADED,false,true);
        store.maxLevel=level;
        LodTile edge=store.getOrCreate(level,tile,tile,1);
        int clipped=-1;
        for(int i=0;i<CELL_COUNT;++i){
            if(isOuterCell(level,tile,tile,i)){
                check(edge.height[i]==0&&(edge.flags[i]&LodTile.CENTER)!=0,"Outer cell requested a seed");
                continue;
            }
            int cx=representative(level,tile,i&15),cz=representative(level,tile,i>>4);
            check(insideChunk(cx,cz),"Illegal representative");
            LodSample sample=new LodSample(cx,cz,LodSample.SOURCE_DISK);
            Arrays.fill(sample.height,(short)81);
            Arrays.fill(sample.groundHeight,(short)81);
            int[] colors=new int[CELL_COUNT];
            short[] states=new short[CELL_COUNT];
            store.applySample(sample,colors,colors,states,states,sample.groundHeight,colors,level,2);
            check(edge.height[i]==81&&(edge.flags[i]&LodTile.CENTER)!=0,"Seed did not satisfy a clipped cell");
            if(clippedRepresentative(level,tile,tile,i)){
                clipped=i;
                check((edge.flags[i]&LodTile.CLIPPED_CENTER)!=0,"Missing boundary cache marker");
            }
        }
        check(edge.isCompleteFor(),"Boundary tile never became ready");
        if(clipped<0)return;
        LodRegionIO.TileData data=LodRegionIO.TileData.copyOf(edge);
        LodStore reopened=new LodStore(region->region.state=LodStore.REGION_LOADED,false,true);
        reopened.mergeLoaded(reopened.regionFor(level,tile,tile),List.of(data),3);
        check(reopened.get(level,tile,tile).isCompleteFor(),"Reopen discarded a valid boundary sample");
        data.flags[clipped]&=~LodTile.CLIPPED_CENTER;
        LodStore old=new LodStore(region->region.state=LodStore.REGION_LOADED,false,true);
        old.mergeLoaded(old.regionFor(level,tile,tile),List.of(data),3);
        check((old.get(level,tile,tile).flags[clipped]&LodTile.CENTER)==0,"Old outside representative survived");
    }

    private static void checkFog() {
        LodLoadingFog fog=new LodLoadingFog();
        float radius=1000;
        long t=1;
        fog.advance(t,radius,900,0,true);
        check(fog.fullWorldLinearStrength(true,radius)==1,"Missing terrain lost loading fog");
        check(fog.fullWorldLinearStrength(false,radius)==0,"Circular fog returned with loading fog off");
        fog.advance(t+=1_000_000,radius,radius,0,true);
        check(fog.fullWorldLinearStrength(true,radius)>0&&fog.fullWorldLinearStrength(true,radius)<1,
                "World edge reveal did not begin from the existing fog distance");
        for(int i=0;i<4;++i)fog.advance(t+=100_000_000,radius,radius,0,true);
        check(fog.fullWorldLinearStrength(true,radius)==0,"Settled square still fades at its opposite corner");
        float movedWhole=LodLoadingFog.movedFrontier(radius,radius,true,60,0);
        fog.advance(t+=1_000_000,radius,movedWhole,0,true);
        check(fog.fullWorldLinearStrength(true,radius)==0,"Travel reduced the complete square");
        float movedGap=LodLoadingFog.movedFrontier(750,radius,true,30,40);
        check(movedGap==700&&LodLoadingFog.movedFrontier(radius,radius,false,30,40)==950,
                "Travel ignored an incomplete or radial frontier");
        fog.advance(t+1_000_000,radius,movedGap,0,true);
        check(fog.fullWorldLinearStrength(true,radius)==1,"Travel lost the loading frontier");

        LodLoadingFog cached = new LodLoadingFog();
        cached.advance(t,DIAGONAL,0,32,true);
        cached.advance(t+=50_000_000,DIAGONAL,DIAGONAL,32,true);
        check(cached.end()>64&&cached.end()<DIAGONAL,"Cached terrain should reveal smoothly");
        for(int i=0;i<20;++i)cached.advance(t+=50_000_000,DIAGONAL,DIAGONAL,32,true);
        check(cached.fullWorldLinearStrength(true,DIAGONAL)==0,"Complete cached world stayed hidden by local fog");
    }

    public static void main(String[] args) {
        checkRoots();
        checkFog();
        for(int level:new int[]{5,9,14,16,22}){
            checkSamples(level,MIN);
            checkSamples(level,END-1);
        }
        System.out.println("PASS: clipped roots partition the legal square at centre and corners, boundary samples stay legal, and saved representatives round-trip");
    }
}

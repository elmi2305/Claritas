package makamys.neodymium.lod;

/**
 * One immutable-after-publish transfer map for a coarse draw. A set bit
 * means that a complete, resident descendant owns this footprint instead.
 * Unlike the ordinary 4x4 split this does not require any intermediate
 * parent, predictive mesh, depth readback or modification of the terrain.
 * A row is exactly one ivec4. Only clipped draws have a map.
 */
final class LodSurfaceCut {
    static final int LEVELS=7, SIDE=1<<LEVELS, WORDS=SIDE*4;
    final int[] holes;
    LodSurfaceCut(){this(new int[WORDS]);}
    private LodSurfaceCut(int[] bits){holes=bits;}
    private long area;
    // Each accepted child has four possible new vertical interfaces.
    // Record only the rectangles, not a dense per-sample material image.
    private int[] rectangles;
    private int count;
    private int[] rims;
    private int words;
    private long rimVersion=-1;
    private int rimMask;
    // Coarse dry heights (including snow) are exact eighths. Store the
    // side/fill/deep triplets once per material, not three times per cell.
    // A water-only draw uses the shared empty value. This is worker-built
    // and immutable after publication, like the rest of the mesh result.
    static final class Shelf {
        static final Shelf EMPTY=new Shelf(false);
        private final int[] columns;
        private long[] materials;
        private int words;
        // Lazy render-thread-only cache. The worker's columns and
        // material triples remain immutable. Neither empty shelves nor
        // whole owners pay for a 128x128 mask here.
        private LodSurfaceCut ordinary;
        Shelf(){this(true);}
        private Shelf(boolean land){
            columns=land?new int[256]:null;
            materials=land?new long[24]:null;
        }
        int bytes(){return columns==null?0:4*columns.length+8*materials.length;}
        // Negative stores only the height at which an adjacent land
        // wall already ends. Never emit an opaque wall for this cell.
        void wetEdge(int cell,int height8){columns[cell]=-height8;}
        int observedHeight8(int cell){
            if(columns==null)return 0;
            int v=columns[cell];
            return v<0?v:v>>>8;
        }
        void put(int cell,int height8,long side,long fill,long deep){
            int slot=0;
            while(slot<words&&(materials[slot]!=side||materials[slot+1]!=fill||materials[slot+2]!=deep))slot+=3;
            if(slot==words){
                if(words==materials.length)materials=java.util.Arrays.copyOf(materials,words*2);
                materials[words++]=side;materials[words++]=fill;materials[words++]=deep;
            }
            columns[cell]=(height8<<8)|(slot/3);
        }
    }
    static long material(int icon,int color){
        return ((long)(icon&65535)<<24)|(color&0xffffffL);
    }
    static boolean needsShelf(int level,boolean wave){
        return level>=3&&level<=9&&!(level==3&&wave);
    }
    static Shelf capture(LodMesher.Input in){
        if(!in.complete||!needsShelf(in.level,in.waveEdges))return null;
        Shelf data=null;
        for(int i=0;i<256;i++){
            if(in.height[i]<=0||(in.flags[i]&LodTile.KNOWN)==0||in.water[i])continue;
            if(data==null)data=new Shelf();
            data.put(i,Math.round((in.height[i]+in.topOffset[i])*8),material(in.sideIcon[i],in.aux[i]),
                    material(in.fillIcon[i],in.fillColor[i]),material(in.deepIcon[i],in.deepColor[i]));
        }
        if(data!=null)for(int i=0;i<256;i++){
            if(in.water[i]&&in.height[i]>0&&(in.flags[i]&LodTile.KNOWN)!=0)
                data.wetEdge(i,(int)Math.ceil((in.height[i]+in.topOffset[i])*8));
        }
        return data==null?Shelf.EMPTY:data;
    }
    private void rectangle(int x,int z,int side){
        if(rectangles==null)rectangles=new int[4];
        if(count==rectangles.length)rectangles=java.util.Arrays.copyOf(rectangles,count*2);
        rectangles[count++]=x|(z<<8)|(side<<16);
    }

    static boolean transfer(LodTile owner,int mask,LodTile child,
                            java.util.IdentityHashMap<LodTile,LodSurfaceCut> cuts){
        int gap=owner.level-child.level;
        if(gap<1||gap>LEVELS||owner.tx!=child.tx>>gap||owner.tz!=child.tz>>gap)return false;
        int side=SIDE>>gap,left=(child.tx*side)&127,top=(child.tz*side)&127;
        // Existing native/regular coverage always wins. Never compete for
        // a quadrant, even if only part of it was already redistributed.
        for(int z=top;z<top+side;z+=32)for(int x=left;x<left+side;x+=32)
            if((mask&(1<<((z>>5)*4+(x>>5))))==0)return false;
        LodSurfaceCut cut=cuts.computeIfAbsent(owner,o->new LodSurfaceCut());
        int word=left>>5,n=Math.max(1,side>>5);
        int bits=side>=32?-1:((1<<side)-1)<<(left&31);
        for(int z=top;z<top+side;z++)for(int w=word;w<word+n;w++)
            if((cut.holes[z*4+w]&bits)!=0)return false;
        for(int z=top;z<top+side;z++)for(int w=word;w<word+n;w++)
            cut.holes[z*4+w]|=bits;
        int span=LodMath.tileSizeBlocks(child.level);
        cut.area+=span*(long)span;
        if(owner.level>=3&&owner.level<=9)cut.rectangle(left,top,side);
        return true;
    }
    // Ordinary masks can include native chunks. Keep those interfaces
    // under the original handoff and world clipping policy.
    static boolean outsideHandoff(LodTile tile,double eyeX,double eyeZ){
        int size=LodMath.tileSizeBlocks(tile.level),x=tile.tx*size,z=tile.tz*size;
        return !LodWorldBounds.needsClipping(x,z,size)
                &&(eyeX<x-2816||eyeX>x+size+2816||eyeZ<z-2816||eyeZ>z+size+2816);
    }
    static LodSurfaceCut backing(LodTile tile){
        if(tile.surfaceCut!=null)return tile.surfaceCut;
        Shelf shelf=tile.cutFaces;
        if(tile.drawCoverageMask==LodDrawSelection.FULL_DRAW_MASK||shelf==null||shelf==Shelf.EMPTY)return null;
        if(shelf.ordinary==null)shelf.ordinary=new LodSurfaceCut(null);
        return shelf.ordinary;
    }


    /**
     * A cut through an opaque shelf exposes its interior even where the old
     * same-level edge had no vertical face at all. Emit only the solid side
     * owned by the uncut cell. Never add a water surface, flatten the crest
     * or extend the height past what the resident mesh actually contains.
     * Cache the derived faces for this published mask and mesh revision.
     */
    int rimWords(LodTile tile){return rimWords(tile,true);}
    int rimWords(LodTile tile,boolean includeQuarters){
        if(tile.cutFaces==null||tile.cutFaces==Shelf.EMPTY)return 0;
        int mask=tile.drawCoverageMask|(includeQuarters?65536:0);
        if(rimVersion==tile.gpuLayoutRevision&&rimMask==mask)return words;
        rimVersion=tile.gpuLayoutRevision;rimMask=mask;words=0;
        int step=1<<Math.max(0,LEVELS-tile.level);
        // A normal grandchild can cut the same interior shelf as a
        // direct overlay. Process the disjoint union. rim() rejects
        // an interface wholly inside any group of removed areas.
        int quarters=includeQuarters?(LodDrawSelection.FULL_DRAW_MASK&~mask):0;
        for(int j=0;j<count||quarters!=0;j++){
            int x,z,n;
            if(j<count){
                int rect=rectangles[j];x=rect&127;z=(rect>>8)&127;n=rect>>>16;
            }else{
                int q=Integer.numberOfTrailingZeros(quarters);
                quarters&=quarters-1;x=(q&3)<<5;z=(q>>2)<<5;n=32;
            }
            // Split on every possible neighbor change, and also within
            // a chunk if the parent's mesh has eight-block cells.
            int stride=Math.min(step,8);
            for(int k=0;k<n;k+=stride){
                rim(tile,x-1,z+k,1,stride);
                rim(tile,x+n,z+k,0,stride);
                rim(tile,x+k,z-1,3,stride);
                rim(tile,x+k,z+n,2,stride);
            }
        }
        return words;
    }
    int[] rimData(){return rims;}

    private void rim(LodTile tile,int x,int z,int face,int stride){
        if((x|z)<0||x>=SIDE||z>=SIDE)return;
        if(holes!=null&&(holes[z*4+(x>>5)]&(1<<(x&31)))!=0
                ||(tile.drawCoverageMask&(1<<((z>>5)*4+(x>>5))))==0)return;
        Shelf shelf=tile.cutFaces;
        int column=shelf.columns[(x>>3)+16*(z>>3)],height=column>>>8;
        if(column<=0)return; // water or missing
        // At a cell boundary the resident mesh already has the part
        // down to its old neighbor. Drawing that again is coplanar and
        // can shimmer as the lens moves. Inside a single cell the two
        // indices are identical, so the entire new side is required.
        int u=x+(face==0?-1:face==1?1:0),v=z+(face==2?-1:face==3?1:0);
        int old=shelf.columns[(u>>3)+16*(v>>3)];
        int upper=old==0?height:Math.min(height,old<0?-old:old>>>8);
        int unit=1<<(tile.level-3); // blocks per bit of the cut mask
        int px=(x+(face==1?1:0))*unit,pz=(z+(face==3?1:0))*unit;
        int m=(column&255)*3;
        long side=shelf.materials[m],fill=shelf.materials[m+1],deep=shelf.materials[m+2];
        // Same division as LodMesher.emitWalls. A snowy grass edge is
        // one block tall; tiling it down the cut makes a striped cliff.
        int soil=side!=fill&&height>8?height-8:height;
        int rock=fill==deep?0:Math.max(0,Math.min(soil,height-(3+(1<<tile.level))*8));
        int widths=pz|(stride*unit<<16)|(((height+7)>>3)<<23);
        if(upper>soil)band(px,widths,face,upper,soil,side);
        if(Math.min(upper,soil)>rock)band(px,widths,face,Math.min(upper,soil),rock,fill);
        if(rock>0)band(px,widths,face,Math.min(rock,upper),0,deep);
    }
    private void band(int px,int widths,int face,int top,int bottom,long material){
        if(rims==null)rims=new int[64];
        if(words==rims.length)rims=java.util.Arrays.copyOf(rims,words*2);
        rims[words++]=px|((int)(material>>>24)<<16);
        rims[words++]=widths;
        rims[words++]=(top<<16)|bottom;
        rims[words++]=(face<<24)|((int)material&0xffffff);
    }


    // Addresses are always whole chunks or larger, even if the owner
    // is so small that the 128x128 map has redundant subdivisions.
    boolean removed(int cx,int cz,int level){
        int x=((cx<<LEVELS)>>level)&127,z=((cz<<LEVELS)>>level)&127;
        return (holes[z*4+(x>>5)]&(1<<(x&31)))!=0;
    }
    static long area(LodTile t){
        return LodWorldBounds.drawArea(t.level,t.tx,t.tz,t.drawCoverageMask)
                -(t.surfaceCut==null?0:t.surfaceCut.area);
    }
    static boolean same(LodSurfaceCut a,LodSurfaceCut b){
        return a==b||a!=null&&b!=null&&java.util.Arrays.equals(a.holes,b.holes);
    }
}

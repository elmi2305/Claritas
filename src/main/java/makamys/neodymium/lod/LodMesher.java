/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static makamys.neodymium.lod.LodMath.CELLS;
import static makamys.neodymium.lod.LodMath.CELL_COUNT;

/**
 * Builds the mesh of one LOD tile: a heightmap of flat cells (like real terrain, but with cells of
 * {@code 2^level} blocks), with tops, side walls showing the block's side, and corner ambient occlusion.
 * <p>
 * Vertex format (24 bytes): 3 floats position relative to the render anchor, RGBA color, RGBA aux color
 * (for water cells: the lit sea floor, shown under real translucent water), and a packed info int:
 * bits 0-15 texture icon, bits 16-17 face axis (0 top, 1 x wall, 2 z wall), bit 18 water.
 * Bit 19 selects the native height bias for liquid faces and local light for trunks.
 * Thread-safe as long as each thread uses its own instance.
 */
public final class LodMesher {
    public static final int VERTEX_BYTES = 24;
    static final int PACKED_VERTEX_BYTES = 16;
    static final int QUAD_MATERIAL_BYTES = 8;
    static final boolean DEFER_QUAD_MATERIALS = Boolean.getBoolean("neodymium.lod.deferQuadMaterials");
    static final String HEIGHT_SNAPSHOT_POLICY="shared-coarse-land-window-v1";
    private static final int UNKNOWN = -1;
    private static final int PHYSICAL_WATER_MAX_LEVEL = 2;
    private static final int[] AO = {255, 212, 178, 145};
    private static final byte[] EMPTY_PAYLOAD = new byte[0];

    /** Reuses mesh payloads between workers and the upload thread. Retains less than 4 MiB per world. */
    static final class PayloadPool {
        private static final int FIRST_SHIFT = 9;
        private static final int LAST_SHIFT = 18;
        private static final int PER_SIZE = 8;
        private final byte[][][] free = new byte[LAST_SHIFT - FIRST_SHIFT + 1][PER_SIZE][];
        private final int[] counts = new int[free.length];
        private long reuses;

        byte[] borrow(int length) {
            if (length == 0) return EMPTY_PAYLOAD;
            if (length > 1 << LAST_SHIFT) return new byte[length];
            int shift = Math.max(FIRST_SHIFT, 32 - Integer.numberOfLeadingZeros(length - 1));
            int bin = shift - FIRST_SHIFT;
            synchronized (this) {
                if (counts[bin] > 0) {
                    int at = --counts[bin];
                    byte[] payload = free[bin][at];
                    free[bin][at] = null;
                    ++reuses;
                    return payload;
                }
            }
            return new byte[1 << shift];
        }

        synchronized void release(byte[] payload) {
            int shift = Integer.numberOfTrailingZeros(payload.length);
            if (shift < FIRST_SHIFT || shift > LAST_SHIFT || payload.length != 1 << shift) return;
            int bin = shift - FIRST_SHIFT;
            if (counts[bin] < PER_SIZE) free[bin][counts[bin]++] = payload;
        }

        synchronized long reuses() { return reuses; }
    }

    private final PayloadPool payloads;

    public LodMesher() { this(null); }

    LodMesher(PayloadPool payloads) { this.payloads = payloads; }

    /** Everything needed to mesh a tile, copied on the client thread. */
    public static final class Input {
        public final long key;
        public final int version;
        final int sourceVersion;
        public final int level, tx, tz;
        public final short[] height, ground;
        public final long[] detached;
        public final int[] color, aux, groundColor;
        public final byte[] flags;
        public final char[] topIcon = new char[CELL_COUNT], sideIcon = new char[CELL_COUNT], fillIcon = new char[CELL_COUNT];
        public final char[] floorIcon=new char[CELL_COUNT];
        private final char[] waterBedSideIcons;
        private final short[] waterBedEdges;
        /** Color of the wall below the top block (e.g. dirt under grass). */
        public final int[] fillColor = new int[CELL_COUNT];
        /** Further down a wall (stone under dirt), and the trunk under a crown. */
        public final int[] deepColor = new int[CELL_COUNT], trunkColor = new int[CELL_COUNT];
        public final char[] deepIcon = new char[CELL_COUNT], trunkIcon = new char[CELL_COUNT];
        public final boolean[] water = new boolean[CELL_COUNT];
        public final float[] topOffset = new float[CELL_COUNT];
        /** Neighbor heights along the 4 edges (-x, +x, -z, +z), {@link #UNKNOWN} if unknown. */
        public final float[][] edges;
        public final int anchorX, anchorZ;
        /** Built from mostly good data (see {@link LodTile#meshGood}). */
        public final boolean good;
        public final boolean complete;
        public final boolean indexed;
        final boolean packedMaterials;
        final boolean waveEdges;
        final boolean captureSides;
        public final boolean flatTerrain;
        public final LodVegetation vegetation;

        public Input(LodStore store,LodTile t, float[][] edges, int anchorX, int anchorZ, boolean indexed,boolean flatTerrain) {
            this(store,t,edges,anchorX,anchorZ,indexed,flatTerrain,null,false,false,false);
        }

        Input(LodStore store,LodTile t,Heights heights,int anchorX,int anchorZ,boolean indexed,boolean flatTerrain) {
            this(store,t,heights,anchorX,anchorZ,indexed,flatTerrain,false);
        }

        Input(LodStore store,LodTile t,Heights heights,int anchorX,int anchorZ,boolean indexed,boolean flatTerrain,boolean packedMaterials) {
            this(store,t,heights,anchorX,anchorZ,indexed,flatTerrain,packedMaterials,false);
        }

        Input(LodStore store,LodTile t,Heights heights,int anchorX,int anchorZ,boolean indexed,boolean flatTerrain,
                boolean packedMaterials,boolean waveEdges) {
            this(store,t,heights,anchorX,anchorZ,indexed,flatTerrain,packedMaterials,waveEdges,false);
        }

        Input(LodStore store,LodTile t,Heights heights,int anchorX,int anchorZ,boolean indexed,boolean flatTerrain,
                boolean packedMaterials,boolean waveEdges,boolean captureSides) {
            this(store,t,heights.edges,anchorX,anchorZ,indexed,flatTerrain,heights,packedMaterials,waveEdges,captureSides);
        }

        private Input(LodStore store,LodTile t,float[][] edges,int anchorX,int anchorZ,boolean indexed,boolean flatTerrain,
                      Heights heights,boolean packedMaterials,boolean waveEdges,boolean captureSides) {
            this.captureSides=captureSides;
            this.waveEdges=waveEdges;
            this.indexed=indexed;
            this.packedMaterials=indexed&&packedMaterials;
            this.flatTerrain=flatTerrain;
            this.vegetation=t.level==0?t.vegetation:null;
            this.good = t.goodCells() >= CELL_COUNT * 9 / 10;
            this.complete = t.isCompleteFor();
            this.key = t.key;
            this.version = t.meshInputVersion;
            this.sourceVersion=t.dataVersion;
            this.level = t.level;
            this.tx = t.tx;
            this.tz = t.tz;
            this.height = t.height.clone();
            this.color = t.color.clone();
            this.aux = t.aux.clone();
            this.ground = t.copyGround();
            this.detached = t.copyDetached();
            this.groundColor = t.copyGroundColorOrNull();
            this.flags = t.flags.clone();
            this.waterBedSideIcons = level <= PHYSICAL_WATER_MAX_LEVEL && t.waterCells > 0 ? new char[CELL_COUNT] : null;
            this.waterBedEdges = waterBedSideIcons==null ? null : captureWaterBedEdges(store,t);
            for (int i = 0; i < CELL_COUNT; i++) {
                int ts = t.topState[i] & 0xFFFF, ss = t.sideStateAt(i) & 0xFFFF;
                topIcon[i] = (char) LodColors.topIcon(ts);
                sideIcon[i] = (char) LodColors.sideIcon(ss);
                water[i] = LodColors.isWaterState(ts);
                if(water[i]){
                    // Water's side state preserves its floor material, not a water side.
                    floorIcon[i]=(char)LodColors.topIcon(ss);
                    if(floorIcon[i]>4095)floorIcon[i]=0;
                    if(waterBedSideIcons!=null)waterBedSideIcons[i]=(char)LodColors.sideIcon(ss);
                    sideIcon[i]=(char)LodColors.sideIcon(ts);
                }
                int id=ts>>4;
                topOffset[i]=LodColors.surfaceOffset(ts);
                if(t.level>=4 && !water[i]){
                    float h=heights!=null&&heights.interior!=null?heights.interior[i]:renderHeightAt(store,t.level,t.tx*CELLS+(i&15),t.tz*CELLS+(i>>4));
                    if(h>0)height[i]=(short)Math.round(h-topOffset[i]);
                }
                if(net.minecraft.src.Block.snow!=null && id==net.minecraft.src.Block.snow.blockID
                        && net.minecraft.src.Block.blocksList[ss>>4] instanceof net.minecraft.src.BlockGrass)
                    sideIcon[i]=(char)LodColors.snowySideIcon();
                int fs = LodColors.fillState(ss);
                if (fs != ss) {
                    fillIcon[i] = (char) LodColors.sideIcon(fs);
                    fillColor[i] = LodColors.sideColor(fs >> 4, fs & 15, 0);
                } else {
                    fillIcon[i] = sideIcon[i];
                    fillColor[i] = t.aux[i];
                }
                int ds = LodColors.deepState(fs);
                if (ds != fs && !water[i]) {
                    deepIcon[i] = (char) LodColors.sideIcon(ds);
                    deepColor[i] = LodColors.sideColor(ds >> 4, ds & 15, 0);
                } else {
                    deepIcon[i] = fillIcon[i];
                    deepColor[i] = fillColor[i];
                }
                if ((flags[i] & LodTile.TRUNK) != 0) {
                    int ls = LodColors.logState(ts, ss);
                    trunkIcon[i] = (char) LodColors.sideIcon(ls);
                    trunkColor[i] = LodColors.sideColor(ls >> 4, ls & 15, 0);
                }
            }
            this.edges = edges;
            this.anchorX = anchorX;
            this.anchorZ = anchorZ;
        }
    }

    public static sealed class Result permits RetryResult {
        public final long key;
        public final int version;
        final int sourceVersion;
        final LodSurfaceCut.Shelf cutFaces;
        final boolean waveEdges;
        public final int anchorX, anchorZ;
        /** Only the first {@link #dataLength} bytes are part of the mesh. */
        public final byte[] data;
        public final int dataLength;
        public final int vertexCount;
        int waterSurfaceVertices;
        public final int minY, maxY;
        public final int[] faceCounts;
        public final float[] bounds;
        public final boolean good;
        public final boolean complete;
        final boolean packedMaterials;
        private PayloadPool payloadOwner;

        Result(Input in, byte[] data, int vertexCount, int minY, int maxY) {
            this(in, data, data.length, vertexCount, minY, maxY, null, null);
        }

        private Result(Input in, byte[] source, int sourceLength, int vertexCount, int minY, int maxY,
                byte[] directions, PayloadPool payloads) {
            this.key = in.key;
            this.version = in.version;
            this.sourceVersion=in.sourceVersion;
            // Immutable worker snapshot for exact partial-parent side closure.
            this.cutFaces=in.captureSides&&vertexCount>0?LodSurfaceCut.capture(in):null;
            this.waveEdges=in.waveEdges;
            this.good = in.good;
            this.complete = in.complete;
            this.packedMaterials = in.packedMaterials;
            this.anchorX = in.anchorX;
            this.anchorZ = in.anchorZ;
            if(in.indexed && vertexCount>0){
                if((vertexCount&3)!=0)throw new IllegalArgumentException("LOD quad vertex count: "+vertexCount);
                int quads = vertexCount / 4;
                faceCounts = new int[7];
                bounds = new float[]{Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                        Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
                dataLength = packedMaterials ? vertexCount * PACKED_VERTEX_BYTES + quads * QUAD_MATERIAL_BYTES
                        : vertexCount * VERTEX_BYTES;
                data = sortFaces(source, vertexCount, packedMaterials, dataLength,
                        directions == null ? new byte[quads] : directions, faceCounts, bounds, payloads);
            }else{
                data = source;
                dataLength = sourceLength;
                faceCounts = null;
                bounds = null;
            }
            this.vertexCount = vertexCount;
            this.minY = minY;
            this.maxY = maxY;
            payloadOwner = payloads;
        }

        /** After the client uploads or discards this result, its payload is invalid. */
        void releasePayload() {
            if (payloadOwner != null) {
                payloadOwner.release(data);
                payloadOwner = null;
            }
        }
    }

    /** Only a recovery job carries its originating tile until final retirement.
     * Normal results keep their exact field layout and payload ownership. */
    static final class RetryResult extends Result {
        final LodTile owner;
        private RetryResult(LodTile owner,Input in,byte[] src,int bytes,int count,int min,int max,byte[] dirs,PayloadPool pool){
            super(in,src,bytes,count,min,max,dirs,pool);this.owner=owner;
        }
    }

    /** Stable partition of complete quads: top,-X,+X,-Z,+Z,bottom,other.
     * Preserve all original vertices and AO diagonals. */
    private static byte[] sortFaces(byte[] source, int vertices, boolean packedMaterials, int length,
            byte[] directions, int[] counts, float[] bounds, PayloadPool payloads) {
        int quads=vertices/4,quadBytes=4*VERTEX_BYTES;
        ByteBuffer data=ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        for(int q=0;q<quads;++q){
            int at=q*quadBytes;
            float ax=data.getFloat(at),ay=data.getFloat(at+4),az=data.getFloat(at+8);
            float bx=data.getFloat(at+VERTEX_BYTES)-ax,by=data.getFloat(at+VERTEX_BYTES+4)-ay,bz=data.getFloat(at+VERTEX_BYTES+8)-az;
            float cx=data.getFloat(at+2*VERTEX_BYTES)-ax,cy=data.getFloat(at+2*VERTEX_BYTES+4)-ay,cz=data.getFloat(at+2*VERTEX_BYTES+8)-az;
            float nx=by*cz-bz*cy,ny=bz*cx-bx*cz,nz=bx*cy-by*cx;
            int direction=6;
            if(ny!=0 && nx==0 && nz==0)direction=ny>0?0:5;
            else if(nx!=0 && ny==0 && nz==0)direction=nx<0?1:2;
            else if(nz!=0 && nx==0 && ny==0)direction=nz<0?3:4;
            directions[q]=(byte)direction;counts[direction]+=4;
            for(int v=0;v<4;++v)for(int axis=0;axis<3;++axis){float p=data.getFloat(at+v*VERTEX_BYTES+axis*4);bounds[axis]=Math.min(bounds[axis],p);bounds[axis+3]=Math.max(bounds[axis+3],p);}
        }
        int[] next=new int[7];for(int i=1;i<7;++i)next[i]=next[i-1]+counts[i-1];
        int materialStart=vertices*PACKED_VERTEX_BYTES;
        byte[] sorted = payloads == null ? new byte[length] : payloads.borrow(length);
        for(int q=0;q<quads;++q){
            int d=directions[q], first=next[d], at=q*quadBytes;
            if(packedMaterials){
                // Bit 7 flags deferred material fetch. Water and local light need it at the vertex.
                boolean deferred = DEFER_QUAD_MATERIALS && (data.getInt(at + 20) & (3 << 18)) == 0;
                for(int v=0;v<4;++v){
                    int channel = (first+v)*PACKED_VERTEX_BYTES;
                    System.arraycopy(source,at+v*VERTEX_BYTES,sorted,channel,PACKED_VERTEX_BYTES);
                    if(deferred)sorted[channel+15]|=0x80;
                }
                // Every emitted quad has one auxiliary color and one material word.
                System.arraycopy(source,at+PACKED_VERTEX_BYTES,sorted,materialStart+(first/4)*QUAD_MATERIAL_BYTES,QUAD_MATERIAL_BYTES);
            }else System.arraycopy(source,at,sorted,first*VERTEX_BYTES,quadBytes);
            next[d]+=4;
        }
        return sorted;
    }
    private ByteBuffer buf = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN);
    private byte[] faceDirections = EMPTY_PAYLOAD;
    private final boolean[] used = new boolean[CELL_COUNT];
    /** Per cell: AO shade of the 4 top corners (x0z0, x0z1, x1z1, x1z0), 0 if unoccluded. */
    private final int[] cornerAo = new int[CELL_COUNT];
    private int minY, maxY;
    private float eps;
    private float dryVerticalOverlap;
    private float quarterInset;
    private boolean indexed;
    private int levelBits;
    private int quadVertex;

    /**
     * Gathers the terrain height just outside each of the 4 tile edges (client thread). The neighbor may be
     * at another level, so this looks the height up across levels.
     */
    public static float[][] gatherEdges(LodStore store, LodTile t) {
        float[][] e = new float[4][CELLS];
        int gx = t.tx * CELLS, gz = t.tz * CELLS;
        for (int k = 0; k < CELLS; k++) {
            e[0][k] = renderHeightAt(store,t.level, gx - 1, gz + k);
            e[1][k] = renderHeightAt(store,t.level, gx + CELLS, gz + k);
            e[2][k] = renderHeightAt(store,t.level, gx + k, gz - 1);
            e[3][k] = renderHeightAt(store,t.level, gx + k, gz + CELLS);
        }
        return e;
    }

    /** Bed heights on the four adjoining grids at this detail level. Zero means unknown. */
    private static short[] captureWaterBedEdges(LodStore store,LodTile tile){
        short[] beds=new short[4*CELLS];
        for(int dir=0;dir<4;++dir){
            int dx=dir<2 ? dir*2-1 : 0;
            int dz=dir>=2 ? (dir-2)*2-1 : 0;
            LodTile neighbor=store.get(tile.level,tile.tx+dx,tile.tz+dz);
            if(neighbor==null||neighbor.waterCells==0)continue;
            for(int along=0;along<CELLS;++along){
                int x=dir<2 ? (dir==0?CELLS-1:0) : along;
                int z=dir>=2 ? (dir==2?CELLS-1:0) : along;
                int k=z*CELLS+x,top=neighbor.topState[k]&65535;
                if((neighbor.flags[k]&LodTile.CENTER)==0 || !LodColors.isWaterState(top)
                        || LodColors.surfaceOffset(top)==0 || neighbor.groundAt(k)>=neighbor.height[k])continue;
                int icon=LodColors.topIcon(neighbor.sideStateAt(k)&65535);
                if(icon>0&&icon<=4095)beds[dir*CELLS+along]=neighbor.groundAt(k);
            }
        }
        return beds;
    }

    /** One client-thread snapshot shared by coarse interiors and all four seams. */
    static final class Heights {
        final float[] interior;
        final float[][] edges;
        Heights(float[] interior,float[][] edges){this.interior=interior;this.edges=edges;}
    }

    static Heights captureHeights(LodStore store,LodTile tile){
        // Water does not use the relief filter. Keep its cheap edge-only path,
        // also for a sparse provisional tile with very few known land cells.
        if(tile.level<4||tile.known-tile.waterCells<16)return new Heights(null,gatherEdges(store,tile));
        // Centres cover [-1,16]; the unchanged radius-three filter needs [-4,19].
        // Read each raw world-height query once, including cross-level fallback.
        int gx=tile.tx*CELLS,gz=tile.tz*CELLS,x0=gx-4,z0=gz-4;
        float[] raw=new float[24*24],interior=new float[CELL_COUNT];
        for(int z=0;z<24;++z)for(int x=0;x<24;++x)raw[z*24+x]=store.heightAt(tile.level,x0+x,z0+z);
        float[][] edges=new float[4][CELLS];
        for(int z=-1;z<=CELLS;++z)for(int x=-1;x<=CELLS;++x){
            if((x<0||x==CELLS)&&(z<0||z==CELLS))continue;
            float h=renderHeightAt(store,tile.level,gx+x,gz+z,raw,x0,z0);
            if(x<0)edges[0][z]=h;else if(x==CELLS)edges[1][z]=h;
            else if(z<0)edges[2][x]=h;else if(z==CELLS)edges[3][x]=h;
            else interior[z*CELLS+x]=h;
        }
        return new Heights(interior,edges);
    }

    /** Limit coarse-cell cliffs, never the detailed band or stored world samples.
     * The same world-coordinate rule is used for interiors and shared edges. */
    private static float renderHeightAt(LodStore store,int level,int gx,int gz){
        return renderHeightAt(store,level,gx,gz,null,0,0);
    }
    private static float renderHeightAt(LodStore store,int level,int gx,int gz,float[] raw,int x0,int z0){
        float h=raw==null?store.heightAt(level,gx,gz):raw[(gz-z0)*24+gx-x0];
        if(level<4||h<=0)return h;
        LodTile tile=store.get(level,gx>>4,gz>>4);int i=(gz&15)*CELLS+(gx&15);
        if(tile==null||(tile.flags[i]&LodTile.KNOWN)==0||LodColors.isWaterState(tile.topState[i]&65535))return h;
        float low=h;
        int step=Math.min(24,1<<level);
        // Spread the relief over several cells instead of merely moving a tall
        // one-cell cliff inland. Water and all raw samples remain untouched.
        for(int dz=-3;dz<=3;++dz)for(int dx=-3;dx<=3;++dx){
            int distance=Math.max(Math.abs(dx),Math.abs(dz));if(distance==0)continue;
            float n=raw==null?store.heightAt(level,gx+dx,gz+dz):raw[(gz+dz-z0)*24+gx+dx-x0];
            if(n>0)low=Math.min(low,n+step*distance);
        }
        // Couple vertical voxel size to horizontal screen error. At the split
        // threshold this removes subpixel relief (about <0.5px at High), rather
        // than paying side walls for every one-block height change. Sea level
        // is the shared origin so coast and water surfaces remain joined.
        int verticalStep=Math.min(16,1<<Math.max(0,level-3));
        return low<64?low:Math.max(64,63+Math.round((low-63)/verticalStep)*verticalStep);
    }

    /** One heightmap layer to mesh: the ground (all cells) or the tree crowns (crown cells of fine levels). */
    private static final class Layer {
        final boolean[] present = new boolean[CELL_COUNT];
        /** Top face height. */
        final float[] h = new float[CELL_COUNT];
        /** Height this cell presents to neighbors (crown layer: crown top, or ground where there is no crown). */
        final float[] nh = new float[CELL_COUNT];
        final int[] topColor = new int[CELL_COUNT], wallColor = new int[CELL_COUNT], fillColor = new int[CELL_COUNT];
        final char[] topIcon = new char[CELL_COUNT], wallIcon = new char[CELL_COUNT], fillIcon = new char[CELL_COUNT];
        final int[] deepColor = new int[CELL_COUNT];
        final char[] deepIcon = new char[CELL_COUNT];
        /** Walls never go below this (bottom of a floating crown). */
        final float[] floor = new float[CELL_COUNT];
        boolean chunkBorderWalls;
        boolean underside;
    }

    private final Layer groundLayer = new Layer(), crownLayer = new Layer();

    /** Fills the two layers. At one-block detail, saved voxel runs take the place of a crown or roof heightfield. */
    private void setupLayers(Input in) {
        Layer g = groundLayer, cr = crownLayer;
        g.chunkBorderWalls = true;
        g.underside = false;
        cr.chunkBorderWalls = false;
        cr.underside = true;
        for (int k = 0; k < CELL_COUNT; k++) {
            boolean known = known(in, k);
            boolean detailed = !in.water[k] && in.vegetation != null && in.vegetation.hasGroundDetail(k, in.detached == null ? 0L : in.detached[k]);
            boolean crown = known && in.level <= 2 && in.groundColor != null && in.groundColor[k] != 0 && in.ground[k] < in.height[k] - 1 && !in.water[k];
            g.present[k] = known && (!detailed || in.ground[k]>0);
            g.h[k] = crown || detailed ? in.ground[k] : in.height[k]+in.topOffset[k];
            g.nh[k] = g.present[k] ? g.h[k] : UNKNOWN;
            // Horizontal raster overlap must not set the base height
            // of a distant dry bank. Use the same vertical amount as
            // emitSide so the lower vertex never falls below Y=0.
            g.floor[k] = in.water[k]?eps:dryVerticalOverlap;
            if (crown) {
                // Ground below the trees: its own color; walls show the fill (dirt).
                g.topColor[k] = in.groundColor[k];
                g.topIcon[k] = 0;
                g.wallColor[k] = in.fillColor[k];
                g.wallIcon[k] = in.fillIcon[k];
            } else {
                g.topColor[k] = in.color[k];
                g.topIcon[k] = in.topIcon[k];
                g.wallColor[k] = in.water[k] ? in.color[k] : in.aux[k];
                g.wallIcon[k] = in.sideIcon[k];
            }
            g.fillColor[k] = in.water[k] ? g.wallColor[k] : in.fillColor[k];
            g.fillIcon[k] = in.water[k] ? g.wallIcon[k] : in.fillIcon[k];
            g.deepColor[k] = in.water[k] ? g.fillColor[k] : in.deepColor[k];
            g.deepIcon[k] = in.water[k] ? g.fillIcon[k] : in.deepIcon[k];
            if(detailed){
                int state=in.vegetation.groundState[k]&65535,biome=in.vegetation.biomes[k]&255;
                g.topColor[k]=LodColors.topColor(state>>4,state&15,biome);g.topIcon[k]=(char)LodColors.topIcon(state);
                g.wallColor[k]=LodColors.sideColor(state>>4,state&15,biome);g.wallIcon[k]=(char)LodColors.sideIcon(state);
                int fill=LodColors.fillState(state),deep=LodColors.deepState(fill);
                g.fillColor[k]=LodColors.sideColor(fill>>4,fill&15,biome);g.fillIcon[k]=(char)LodColors.sideIcon(fill);
                g.deepColor[k]=LodColors.sideColor(deep>>4,deep&15,biome);g.deepIcon[k]=(char)LodColors.sideIcon(deep);
            }

            cr.present[k] = crown && !detailed;
            cr.h[k] = in.height[k]+in.topOffset[k];
            cr.nh[k] = !known ? UNKNOWN : crown ? cr.h[k] : g.h[k];
            cr.topColor[k] = in.color[k];
            cr.topIcon[k] = in.topIcon[k];
            cr.wallColor[k] = in.aux[k];
            cr.wallIcon[k] = in.sideIcon[k];
            cr.fillColor[k] = in.aux[k];
            cr.fillIcon[k] = in.sideIcon[k];
            cr.deepColor[k] = cr.fillColor[k];
            cr.deepIcon[k] = cr.fillIcon[k];
            // A crown is a few blocks thick; below it you see trunks and the ground.
            cr.floor[k] = crown ? Math.max(in.ground[k] + 1, in.height[k] - 4) : 0;
            skyLight[k] = crown ? 15 - Math.min(4, (int)Math.ceil(cr.h[k] - cr.floor[k])) : 15;
        }
        // The ground under crowns is in shade, lit from the gaps beside them: sky light seeps in
        // sideways, losing one level per block, like vanilla's light propagation.
        int c = 1 << in.level;
        for (int pass = 0; pass < 2; pass++) {
            for (int k = 0; k < CELL_COUNT; k++) {
                if (!cr.present[k])
                    continue;
                int i = k & 15, j = k >> 4, best = skyLight[k];
                if (i > 0) best = Math.max(best, skyLight[k - 1] - c);
                if (i < CELLS - 1) best = Math.max(best, skyLight[k + 1] - c);
                if (j > 0) best = Math.max(best, skyLight[k - CELLS] - c);
                if (j < CELLS - 1) best = Math.max(best, skyLight[k + CELLS] - c);
                skyLight[k] = best;
            }
        }
        for (int k = 0; k < CELL_COUNT; k++) {
            if (!cr.present[k] || skyLight[k] >= 15)
                continue;
            // Only half of the physical darkening: freshly generated real chunks often show vanilla's
            // unlit black under trees, but settled lighting is much brighter than this curve alone.
            int shade = Math.round(255 * (0.5f + 0.5f * LodColors.lightBrightness(skyLight[k])));
            g.topColor[k] = shadeColor(g.topColor[k], shade);
            g.wallColor[k] = shadeColor(g.wallColor[k], shade);
            g.fillColor[k] = shadeColor(g.fillColor[k], shade);
            g.deepColor[k] = shadeColor(g.deepColor[k], shade);
        }
    }

    private final int[] skyLight = new int[CELL_COUNT];

    public Result build(Input in) {
        return build(in,null);
    }
    Result build(Input in,LodTile retryOwner) {
        indexed=in.indexed;quadVertex=0;
        // Opacity comes from the material. Carry the actual tile level through mixed-level draws.
        levelBits=in.level<<24;
        buf.clear();
        minY = Integer.MAX_VALUE;
        maxY = Integer.MIN_VALUE;
        int c = 1 << in.level;
        float ox = (in.tx << (in.level + 4)) - in.anchorX;
        float oz = (in.tz << (in.level + 4)) - in.anchorZ;
        // Quads overlap their neighbors very slightly so that T-junctions between differently merged
        // quads can not leave pixel-sized holes.
        eps = in.flatTerrain?.002f:0.02f*c;
        // At L12 2% of a cell is 81.92 blocks, above sea level
        // and even many hilltops. Keep the width for XZ seams, but
        // close the actual dry height interval independently. Other
        // loading modes and liquid faces retain their existing rules.
        boolean distantBanks=in.captureSides&&in.complete&&in.level>=10&&!in.flatTerrain;
        dryVerticalOverlap=distantBanks?.02f:eps;
        quarterInset=distantBanks?2*Math.ulp(8f*c):0;

        setupLayers(in);
        // A stable face sort keeps these upward quads first in both mesh layouts.
        // The GPU blends only this prefix after drawing the submerged terrain.
        if (in.waterBedEdges != null) {
            Arrays.fill(cornerAo, 0);
            emitTops(in, groundLayer, c, ox, oz, true);
        }
        int waterVertices = buf.position() / VERTEX_BYTES;
        emitLayer(in, groundLayer, c, ox, oz);
        emitLayer(in, crownLayer, c, ox, oz);
        // Native translucent water can look past the last client-data column.
        // Generated terrain has a physical bed too; vegetation data
        // must not decide whether that ray finds a floor or the bright sky.
        if(in.waterBedEdges!=null){
            emitWaterFloors(in,ox,oz,c);
            emitWaterBedSides(in,ox,oz,c);
        }
        if (in.level <= 1)
            emitTrunks(in, c, ox, oz);
        if(in.vegetation!=null)emitVegetation(in,ox,oz);
        emitDetached(in, c, ox, oz);

        Result result = finish(in,retryOwner);
        result.waterSurfaceVertices = waterVertices;
        return result;
    }

    /** Physical beds for the detail levels used at the native handoff. */
    private void emitWaterFloors(Input in,float ox,float oz,int c){
        java.util.Arrays.fill(used,false);
        for(int z=0;z<CELLS;++z)for(int x=0;x<CELLS;++x){
            int k=z*CELLS+x;
            if(used[k]||!waterFloor(in,k))continue;
            int width=1,depth=1;
            while(x+width<CELLS&&sameWaterFloor(in,k,k+width))++width;
            outer:while(z+depth<CELLS){
                for(int dx=0;dx<width;++dx)if(!sameWaterFloor(in,k,(z+depth)*CELLS+x+dx))break outer;
                ++depth;
            }
            for(int dz=0;dz<depth;++dz)for(int dx=0;dx<width;++dx)used[(z+dz)*CELLS+x+dx]=true;
            int color=rgba(0xff000000|(in.aux[k]&0xffffff));
            int light=(rgba(in.aux[k])&0xffffff)|(in.aux[k]&0xff000000);
            int info=in.floorIcon[k]|(1<<19)|(1<<21);
            top(ox+x*c-.005f,oz+z*c-.005f,ox+(x+width)*c+.005f,oz+(z+depth)*c+.005f,in.ground[k],color,color,color,color,light,info);
        }
    }
    private static boolean waterFloor(Input in,int k){
        return known(in,k)&&in.water[k]&&in.topOffset[k]!=0&&in.floorIcon[k]!=0&&in.ground[k]<in.height[k];
    }
    private boolean sameWaterFloor(Input in,int first,int other){
        return !used[other]&&waterFloor(in,other)&&in.ground[first]==in.ground[other]
                &&in.aux[first]==in.aux[other]&&in.floorIcon[first]==in.floorIcon[other];
    }

    /** A grazing ray can pass through the vertical gap between two bed tops.
     * Join only measured submerged steps, using the higher bed's material. */
    private void emitWaterBedSides(Input in,float ox,float oz,int c){
        for(int dir=0;dir<4;++dir)for(int line=0;line<CELLS;++line){
            boolean xFace=dir<2;
            for(int from=0;from<CELLS;){
                int k=xFace ? from*CELLS+line : line*CELLS+from;
                int bottom=waterBedNeighbor(in,k,dir,from),top=in.ground[k];
                if(!waterFloor(in,k)||bottom<=0||bottom>=top){
                    ++from;
                    continue;
                }
                int to=from+1;
                while(to<CELLS){
                    int other=xFace ? to*CELLS+line : line*CELLS+to;
                    if(!waterFloor(in,other)||in.ground[other]!=top||in.aux[other]!=in.aux[k]
                            ||in.waterBedSideIcons[other]!=in.waterBedSideIcons[k]
                            ||waterBedNeighbor(in,other,dir,to)!=bottom)break;
                    ++to;
                }
                int color=rgba(shadeColor(0xff000000|(in.aux[k]&0xffffff),xFace?153:204));
                int light=(rgba(in.aux[k])&0xffffff)|(in.aux[k]&0xff000000);
                int info=in.waterBedSideIcons[k]|((xFace?1:2)<<16)|(1<<19)|(1<<21);
                emitSide(dir,line,from,to,bottom,top,color,color,light,info,ox,oz,c);
                from=to;
            }
        }
    }

    private static int waterBedNeighbor(Input in,int k,int dir,int along){
        int x=k&(CELLS-1),z=k/CELLS;
        int other=switch(dir){
            case 0 -> x>0 ? k-1 : -1;
            case 1 -> x<CELLS-1 ? k+1 : -1;
            case 2 -> z>0 ? k-CELLS : -1;
            default -> z<CELLS-1 ? k+CELLS : -1;
        };
        if(other<0)return in.waterBedEdges[dir*CELLS+along];
        return waterFloor(in,other) ? in.ground[other] : 0;
    }

    private Result finish(Input in,LodTile retryOwner){
        int bytes=buf.position();
        int vertices=bytes/VERTEX_BYTES;
        if (minY > maxY) {
            minY = 0;
            maxY = 0;
        }
        // Face partitioning already creates the independently owned output.
        // Read only the written prefix of this worker's reusable heap buffer.
        if (in.indexed && bytes > 0) {
            int quads = vertices / 4;
            if (faceDirections.length < quads) faceDirections = new byte[quads + quads / 2];
            return finishResult(in,retryOwner,buf.array(),bytes,vertices,faceDirections);
        }
        byte[] out;
        if (bytes == 0) out = EMPTY_PAYLOAD;
        else if (payloads == null) out = Arrays.copyOf(buf.array(), bytes);
        else {
            out = payloads.borrow(bytes);
            System.arraycopy(buf.array(), 0, out, 0, bytes);
        }
        return finishResult(in,retryOwner,out,bytes,vertices,null);
    }
    private Result finishResult(Input in,LodTile retryOwner,byte[] src,int bytes,int vertices,byte[] dirs){
        return retryOwner==null?new Result(in,src,bytes,vertices,minY,maxY,dirs,payloads)
                :new RetryResult(retryOwner,in,src,bytes,vertices,minY,maxY,dirs,payloads);
    }

    private final char[] treeBlocks=new char[256*256];

    /** The coarse representation keeps both surfaces of the island. Expose the portions
     * of each side above and below the adjacent solid interval. At one-block detail
     * the original block runs provide the shape and materials instead. */
    private void emitDetached(Input in, int c, float ox, float oz) {
        if (in.detached == null) return;
        for (int k = 0; k < CELL_COUNT; k++) {
            long surface = in.detached[k];
            if (surface == 0 || in.vegetation != null && in.vegetation.columns[k].length > 0)
                continue;
            int lo = DetachedSurface.bottom(surface), hi = DetachedSurface.top(surface);
            int state = DetachedSurface.topState(surface), base = DetachedSurface.bottomState(surface);
            int biome = DetachedSurface.biome(surface);
            int topColor = rgba(LodColors.topColor(state >> 4, state & 15, biome));
            int baseColor = LodColors.sideColor(base >> 4, base & 15, biome);
            int x = k & 15, z = k >> 4;
            float x0 = ox + x * c, z0 = oz + z * c;
            top(x0, z0, x0 + c, z0 + c, hi, topColor, topColor, topColor, topColor, 0, LodColors.topIcon(state));
            int underside=LodColors.topColor(base >> 4, base & 15, biome);
            bottom(x0, z0, x0 + c, z0 + c, lo, rgba(shadeColor(underside, 128)), LodColors.topIcon(base));
            int foundation=state==base?hi:Math.min(hi,DetachedSurface.foundationTop(surface));
            int wallColor=LodColors.sideColor(state >> 4, state & 15, biome);
            for (int dir = 0; dir < 4; dir++) {
                int nx = x + (dir == 0 ? -1 : dir == 1 ? 1 : 0);
                int nz = z + (dir == 2 ? -1 : dir == 3 ? 1 : 0);
                // Close the layer at tile boundaries, where the adjacent tile may use a different level.
                long neighbor = nx < 0 || nx >= CELLS || nz < 0 || nz >= CELLS ? 0 : in.detached[nz * CELLS + nx];
                int line = dir < 2 ? x : z, pos = dir < 2 ? z : x;
                // Clip each material band separately. A dark platform must
                // not supply the tint and texture of every stair above it.
                for(int start=lo;start<hi;){
                    boolean foot=start<foundation;
                    int end=foot?foundation:hi;
                    int color=rgba(shadeColor(foot?baseColor:wallColor,dir<2?153:204));
                    int info=LodColors.sideIcon(foot?base:state) | (dir<2?1:2)<<16;
                    int upper=Math.max(start,DetachedSurface.top(neighbor));
                    if(upper<end)
                        emitSideWithBottom(dir,line,pos,pos+1,upper,end,color,color,0,info,ox,oz,c);
                    int lower=Math.min(end,DetachedSurface.bottom(neighbor));
                    if(start<lower)
                        emitSideWithBottom(dir,line,pos,pos+1,start,lower,color,color,0,info,ox,oz,c);
                    start=end;
                }
            }
        }
    }

    private void emitVegetation(Input in,float ox,float oz){
        java.util.Arrays.fill(treeBlocks,(char)0);
        for(int k=0;k<256;++k)for(int run:in.vegetation.columns[k])
            for(int y=run&255;y<=((run>>>8)&255);++y)treeBlocks[y*256+k]=(char)(run>>>16);
        for(int k=0;k<256;++k){
            int x=k&15,z=k>>4,biome=in.vegetation.biomes[k]&255;
            for(int run:in.vegetation.columns[k]){
                int lo=run&255,hi=(run>>>8)&255,state=run>>>16;
                int topColor=rgba(LodColors.topColor(state>>4,state&15,biome));
                int sideColor=LodColors.sideColor(state>>4,state&15,biome);
                int xState=state;
                if(LodSampler.isLog(state>>4) && (state&12)==8)xState=state&~12;
                boolean xEnd=LodSampler.isLog(state>>4) && (state&12)==4;
                int xColor=xEnd?LodColors.topColor(state>>4,state&3,biome):LodColors.sideColor(xState>>4,xState&15,biome);
                int topInfo=LodColors.topIcon(state)|(LodSampler.isLeaves(state>>4)?1<<20:0);
                int sideInfo=LodColors.sideIcon(state)|(LodSampler.isLeaves(state>>4)?1<<20:0);
                int xInfo=(xEnd?LodColors.topIcon(state&~12):LodColors.sideIcon(xState))|(LodSampler.isLeaves(state>>4)?1<<20:0);
                float x0=ox+x,x1=x0+1,z0=oz+z,z1=z0+1;
                if(hi==255||treeBlocks[(hi+1)*256+k]==0)
                    top(x0,z0,x1,z1,hi+1,topColor,topColor,topColor,topColor,0,topInfo);
                if(lo>in.ground[k] && (lo==0||treeBlocks[(lo-1)*256+k]==0))
                    bottom(x0,z0,x1,z1,lo,rgba(shadeColor(LodColors.topColor(state>>4,state&15,biome),128)),topInfo);
                for(int dir=0;dir<4;++dir){
                    int nx=x+(dir==0?-1:dir==1?1:0),nz=z+(dir==2?-1:dir==3?1:0);
                    boolean edge=nx<0||nx>15||nz<0||nz>15;int start=-1;
                    for(int y=lo;y<=hi+1;++y){
                        boolean exposed=y<=hi&&(edge||treeBlocks[y*256+nz*16+nx]==0);
                        if(exposed && start<0)start=y;
                        if(!exposed && start>=0){
                            int col=rgba(shadeColor(dir<2?xColor:sideColor,dir<2?153:204));int info=(dir<2?xInfo:sideInfo)|((dir<2?1:2)<<16);
                            if(dir==0)wall(x0,start,z1,x0,y,z1,x0,y,z0,x0,start,z0,col,col,0,info);
                            if(dir==1)wall(x1,start,z0,x1,y,z0,x1,y,z1,x1,start,z1,col,col,0,info);
                            if(dir==2)wall(x0,start,z0,x0,y,z0,x1,y,z0,x1,start,z0,col,col,0,info);
                            if(dir==3)wall(x1,start,z1,x1,y,z1,x0,y,z1,x0,start,z1,col,col,0,info);
                            start=-1;
                        }
                    }
                }
            }
        }
    }

    private void emitLayer(Input in, Layer L, int c, float ox, float oz) {
        computeAo(in, L);
        emitTops(in, L, c, ox, oz, false);
        emitWalls(in, L, c, ox, oz);
    }

    // Even coplanar water quads can meet at different projected Y
    // after curvature and clipping. Only widen the existing sub-block
    // overlap across a full, level, liquid-to-liquid tile edge. The
    // non-integer source height distinguishes it from shore, ice,
    // a different water level and unknown data.
    static float waterLip(float[] edge,int start,int length,float h){
        for(int j=start;j<start+length;j++)if(edge[j]!=h)return 0;
        return 1f/16-.005f;
    }

    // At a grazing angle, 0.005 blocks can project to <1/100 of
    // a raster subpixel. A greedily merged water edge then loses a
    // row where a different-length quad meets it on the SAME plane.
    // Only admit overlap *inside* a complete tile, across exact
    // identical liquid surface heights. Cover both corners of a
    // widened strip as well. Neither a coastline nor any different
    // elevation, unknown, ice or external ownership can qualify.
    static int waterJoins(boolean[] wet,float[] offset,float[] heights,
                          int x,int z,int w,int d,float h){
        int mask=0;
        if(x>0&&sameLiquid(wet,offset,heights,z*16+x-1,16,d,h))mask|=1;
        if(x+w<16&&sameLiquid(wet,offset,heights,z*16+x+w,16,d,h))mask|=2;
        if((mask&1)!=0){x--;w++;}
        if((mask&2)!=0)w++;
        if(z>0&&sameLiquid(wet,offset,heights,(z-1)*16+x,1,w,h))mask|=4;
        if(z+d<16&&sameLiquid(wet,offset,heights,(z+d)*16+x,1,w,h))mask|=8;
        return mask;
    }

    private static boolean sameLiquid(boolean[] wet,float[] offset,float[] heights,
                                      int k,int step,int count,float h){
        for(int i=0;i<count;i++,k+=step)
            if(!wet[k]||offset[k]==0||heights[k]!=h)return false;
        return true;
    }

    private void emitTops(Input in, Layer L, int c, float ox, float oz, boolean waterPass) {
        java.util.Arrays.fill(used, false);
        boolean splitWater = L == groundLayer && in.waterBedEdges != null;

        // Tops, greedy-merged over equal height, color and texture where there is no occlusion.
        for (int j = 0; j < CELLS; j++) {
            for (int i = 0; i < CELLS; i++) {
                int k = j * CELLS + i;
                if (used[k] || !L.present[k] || (splitWater && waterPass != waterFloor(in,k)))
                    continue;
                float h = L.h[k];
                int w = 1, d = 1;
                if (cornerAo[k] == 0) {
                    while (i + w < CELLS && mergeable(in, L, k, j * CELLS + i + w, splitWater, waterPass))
                        w++;
                    outer:
                    while (j + d < CELLS) {
                        for (int a = 0; a < w; a++)
                            if (!mergeable(in, L, k, (j + d) * CELLS + i + a, splitWater, waterPass))
                                break outer;
                        d++;
                    }
                }
                for (int b = 0; b < d; b++)
                    for (int a = 0; a < w; a++)
                        used[(j + b) * CELLS + i + a] = true;
                boolean water = L == groundLayer && in.water[k];
                boolean liquid = water && in.topOffset[k] != 0;
                // A tiny fixed overlap seals rasterization cracks without
                // growing a strip of water into the next tile at coarse LODs.
                float overlap = liquid ? 0.005f : eps;
                float x0 = ox + i * c - overlap, x1 = ox + (i + w) * c + overlap;
                float z0 = oz + j * c - overlap, z1 = oz + (j + d) * c + overlap;
                // The submerged near layer is deliberately excluded:
                // these are opaque distant surfaces only. The ordinary
                // cut mask still applies to both sides in the fragment pass.
                if(liquid&&in.captureSides&&in.complete&&in.level>=4&&!in.flatTerrain){
                    int joins=waterJoins(in.water,in.topOffset,L.nh,i,j,w,d,h);
                    float pad=c/32f-overlap;
                    if((joins&1)!=0)x0-=pad;
                    if((joins&2)!=0)x1+=pad;
                    if((joins&4)!=0)z0-=pad;
                    if((joins&8)!=0)z1+=pad;
                }
                if(liquid&&in.captureSides&&in.complete&&in.level<=7&&!in.flatTerrain){
                    if(i==0)x0-=waterLip(in.edges[0],j,d,h);
                    if(i+w==CELLS)x1+=waterLip(in.edges[1],j,d,h);
                    if(j==0)z0-=waterLip(in.edges[2],i,w,h);
                    if(j+d==CELLS)z1+=waterLip(in.edges[3],i,w,h);
                }
                int info = L.topIcon[k] | (water ? (1 << 18) | (in.floorIcon[k] << 20) : 0)
                        | (liquid ? 1 << 19 : 0);
                int aux = water ? (rgba(in.aux[k])&0xFFFFFF) | (in.aux[k]&0xFF000000) : 0;
                int ao = water ? 0 : cornerAo[k];
                int col = L.topColor[k];
                // Real water surfaces are 8/9 of a block high (a source block's fluid height).
                top(x0, z0, x1, z1, h,
                        rgba(shadeColor(col, aoShade(ao, 0))), rgba(shadeColor(col, aoShade(ao, 1))),
                        rgba(shadeColor(col, aoShade(ao, 2))), rgba(shadeColor(col, aoShade(ao, 3))), aux, info);
                if (L.underside) {
                    // Underside of a crown: in shadow.
                    int under = rgba(shadeColor(col, 150));
                    float y = L.floor[k];
                    bottom(x0, z0, x1, z1, y, under, info);
                }
            }
        }

    }

    private void emitWalls(Input in, Layer L, int c, float ox, float oz) {
        int skirt = Math.max(4, 4 * c);
        // Side walls. For +-z faces runs go along x, for +-x faces along z.
        for (int dir = 0; dir < 4; dir++) {
            boolean xFace = dir < 2;
            int shade = xFace ? 153 : 204;
            for (int line = 0; line < CELLS; line++) {
                int runStart = -1, runColor = 0, runIcon = 0, runAux = 0, runFill = 0, runFillIcon = 0;
                float runTop=0,runBottom=0;
                int runDeep = 0, runDeepIcon = 0;
                boolean runWater = false, runLiquid = false;
                for (int pos = 0; pos <= CELLS; pos++) {
                    int col = 0, icon = 0, aux = 0, fill = 0, fillIcon = 0, deep = 0, deepIcon = 0;
                    float top=0,bottom=0;
                    boolean face = false, water = false, liquid = false;
                    if (pos < CELLS) {
                        int i = xFace ? line : pos;
                        int j = xFace ? pos : line;
                        int k = j * CELLS + i;
                        if (L.present[k]) {
                            top = L.h[k];
                            float nh = neighborHeight(in, L, i, j, dir);
                            if (L == groundLayer && !in.water[k] && in.waterBedEdges != null) {
                                int bed = waterBedNeighbor(in,k,dir,pos);
                                if (bed > 0) nh = bed;
                            }
                            bottom = nh == UNKNOWN ? top - skirt : nh;
                            if (L.chunkBorderWalls && !in.water[k] && onChunkBorder(in, i, j, dir)) {
                                // The neighbor may be a real chunk, whose LOD is discarded, and whose real
                                // columns can be lower than its (coarse) LOD height: then rays that pass its
                                // edge would enter this cell from the side and see the sky. Close that with a
                                // wall hidden inside the neighboring solid terrain. Not for water:
                                // it would show through the real translucent surface.
                                // A native cliff/cave may be much lower than the surface
                                // sample, even with one-block cells. Seal the column all
                                // the way down; adjacent solid terrain hides this skirt.
                                bottom = Math.min(bottom,0);
                            }
                            bottom = Math.max(bottom, L.floor[k]);
                            if (bottom < top) {
                                face = true;
                                water = L == groundLayer && in.water[k];
                                liquid = water && in.topOffset[k] != 0;
                                col = L.wallColor[k];
                                icon = L.wallIcon[k];
                                aux = water ? in.aux[k] : 0;
                                fill = L.fillColor[k];
                                fillIcon = L.fillIcon[k];
                                deep = L.deepColor[k];
                                deepIcon = L.deepIcon[k];
                            }
                        }
                    }
                    if (runStart >= 0 && (!face || top != runTop || bottom != runBottom || col != runColor || icon != runIcon || water != runWater || liquid != runLiquid
                            || fill != runFill || fillIcon != runFillIcon || deep != runDeep || deepIcon != runDeepIcon)) {
                        // Walls get darker towards the bottom: a cheap ambient occlusion that gives the
                        // terraces depth. The darkening is capped for tall walls.
                        int depthShade = Math.max(110, shade - (int)Math.min(runTop - runBottom, 16) * 4);
                        int axisBits = (xFace ? 1 : 2) << 16 | (runWater ? 1 << 18 : 0) | (runLiquid ? 1 << 19 : 0);
                        int auxRgba = runWater ? (rgba(runAux)&0xFFFFFF) | (runAux&0xFF000000) : 0;
                        // Bands from the top: the top block's side (e.g. grass) for one block, the fill
                        // (e.g. dirt) below it, and deep down the rock (stone) that cliffs expose.
                        float wh = runTop - runBottom;
                        float s1 = (runFill != runColor || runFillIcon != runIcon) && wh > 1 ? runTop - 1 : runTop;
                        float s2 = runDeep != runFill || runDeepIcon != runFillIcon
                                ? Math.max(runBottom, Math.min(s1, runTop - 3 - c)) : runBottom;
                        int sh1 = shade + (int)((depthShade - shade) * (runTop - s1) / wh);
                        int sh2 = shade + (int)((depthShade - shade) * (runTop - s2) / wh);
                        if (s1 < runTop)
                            emitSide(dir, line, runStart, pos, s1, runTop, rgba(shadeColor(runColor, shade)),
                                    rgba(shadeColor(runColor, sh1)), auxRgba, runIcon | axisBits, ox, oz, c);
                        if (s2 < s1)
                            emitSide(dir, line, runStart, pos, s2, s1, rgba(shadeColor(runFill, sh1)),
                                    rgba(shadeColor(runFill, sh2)), auxRgba, runFillIcon | axisBits, ox, oz, c);
                        if (runBottom < s2)
                            emitSide(dir, line, runStart, pos, runBottom, s2, rgba(shadeColor(runDeep, sh2)),
                                    rgba(shadeColor(runDeep, depthShade)), auxRgba, runDeepIcon | axisBits, ox, oz, c);
                        runStart = -1;
                    }
                    if (face && runStart < 0) {
                        runStart = pos;
                        runTop = top;
                        runBottom = bottom;
                        runColor = col;
                        runIcon = icon;
                        runWater = water;
                        runLiquid = liquid;
                        runAux = aux;
                        runFill = fill;
                        runFillIcon = fillIcon;
                        runDeep = deep;
                        runDeepIcon = deepIcon;
                    }
                }
            }
        }
    }

    /** Trunks: pillars from the ground up to the bottom of the crown, in the crown's shade. */
    private void emitTrunks(Input in, int c, float ox, float oz) {
        Layer g = groundLayer, cr = crownLayer;
        for (int k = 0; k < CELL_COUNT; k++) {
            if (!cr.present[k] || (in.flags[k] & LodTile.TRUNK) == 0 || in.trunkColor[k] == 0)
                continue;
            float y0 = g.h[k], y1 = cr.floor[k];
            if (y1 <= y0)
                continue;
            int i = k & 15, j = k >> 4;
            float x0 = ox + i * c, z0 = oz + j * c, x1 = x0 + 1, z1 = z0 + 1;
            if (c == 2) {
                int box = in.flags[k] >> LodTile.TRUNK_BOX_SHIFT;
                x1 = x0 + (box >> 1 & 1) + 1;
                x0 += box & 1;
                z1 = z0 + (box >> 3 & 1) + 1;
                z0 += box >> 2 & 1;
            }
            int col = in.trunkColor[k], icon = in.trunkIcon[k];
            int cx = rgba(shadeColor(col, 153)), cz = rgba(shadeColor(col, 204));
            int ix = icon | 1 << 16 | 1 << 19, iz = icon | 2 << 16 | 1 << 19;
            int light=Math.min(15,skyLight[k]+1)*17<<24;
            // Gamma/time-of-day lighting comes from the real lightmap, like native logs.
            wall(x0, y0, z1, x0, y1, z1, x0, y1, z0, x0, y0, z0, cx, cx, light, ix);
            wall(x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1, cx, cx, light, ix);
            wall(x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0, cz, cz, light, iz);
            wall(x1, y0, z1, x1, y1, z1, x0, y1, z1, x0, y0, z1, cz, cz, light, iz);
        }
    }

    /** Corner ambient occlusion of the tops, like vanilla smooth lighting: higher neighbors darken corners. */
    private void computeAo(Input in, Layer L) {
        int maxIndex = in.level <= 2 ? 3 : 2; // coarse cells: softer
        for (int j = 0; j < CELLS; j++) {
            for (int i = 0; i < CELLS; i++) {
                int k = j * CELLS + i;
                cornerAo[k] = 0;
                if (!L.present[k])
                    continue;
                float h = L.h[k];
                int packed = 0;
                // corners: 0 = (-x,-z), 1 = (-x,+z), 2 = (+x,+z), 3 = (+x,-z)
                for (int corner = 0; corner < 4; corner++) {
                    int dx = corner >= 2 ? 1 : -1;
                    int dz = corner == 1 || corner == 2 ? 1 : -1;
                    boolean s1 = heightAt(in, L, i + dx, j) > h;
                    boolean s2 = heightAt(in, L, i, j + dz) > h;
                    boolean dg = heightAt(in, L, i + dx, j + dz) > h;
                    int occ = s1 && s2 ? 3 : (s1 ? 1 : 0) + (s2 ? 1 : 0) + (dg ? 1 : 0);
                    packed |= Math.min(occ, maxIndex) << (corner * 2);
                }
                cornerAo[k] = packed;
            }
        }
    }

    private static int aoShade(int packed, int corner) {
        return AO[(packed >> (corner * 2)) & 3];
    }

    /** Height a neighbor cell presents to this layer, also just outside the tile (via the edges). */
    private static float heightAt(Input in, Layer L, int i, int j) {
        if (i >= 0 && i < CELLS && j >= 0 && j < CELLS)
            return L.nh[j * CELLS + i];
        if ((i < 0 || i >= CELLS) && (j < 0 || j >= CELLS))
            return UNKNOWN; // diagonal outside the tile
        if (i < 0) return in.edges[0][j];
        if (i >= CELLS) return in.edges[1][j];
        if (j < 0) return in.edges[2][i];
        return in.edges[3][i];
    }

    private static boolean edgeCell(int k){
        return k<16||k>=240||(k&15)==0||(k&15)==15;
    }

    private boolean mergeable(Input in, Layer L, int k, int other, boolean splitWater, boolean waterPass) {
        // At a grazing angle two separately merged ocean tiles can
        // disagree on a raster row despite exactly matching heights.
        // Give the exposed ring common endpoints on its actual cell
        // grid. Keep the interior greedy. This neither grows a surface
        // across a shore nor changes water height, shade or material.
        if(in.level>=4&&in.level<=9&&in.captureSides&&in.complete&&!in.flatTerrain
                &&in.water[k]&&in.topOffset[k]!=0&&(edgeCell(k)||edgeCell(other)))return false;
        return !used[other] && L.present[other] && cornerAo[other] == 0 && L.h[other] == L.h[k]
                && L.topColor[other] == L.topColor[k] && L.topIcon[other] == L.topIcon[k]
                && L.floor[other] == L.floor[k]
                && in.water[other] == in.water[k] && (!in.water[k] || in.aux[other] == in.aux[k] && in.floorIcon[other]==in.floorIcon[k]
                && (!splitWater || waterPass == waterFloor(in,other)));
    }

    private void emitSide(int dir, int line, int from, int to, float bottomI, float top, int rgba, int rgbaBottom, int aux, int info,
                          float ox, float oz, int c) {
        float bottom = bottomI - ((info&(1<<18))!=0?eps:dryVerticalOverlap);
        emitSideWithBottom(dir,line,from,to,bottom,top,rgba,rgbaBottom,aux,info,ox,oz,c);
    }

    // Detached walls have an actual underside. A horizontal seam allowance
    // scaled by cell size can extend them tens of blocks down at coarse LOD.
    private void emitSideWithBottom(int dir,int line,int from,int to,float bottom,float top,int rgba,int rgbaBottom,
                                    int aux,int info,float ox,float oz,int c) {
        // At -294912 the original .01 offset rounds straight back
        // onto the masked plane. Account for both the represented
        // coordinate and its size after shader origin subtraction.
        float inset=.01f;
        int edge=line+(dir&1);
        if(quarterInset>0&&(info&(1<<18))==0&&edge>0&&edge<CELLS&&(edge&3)==0)
            inset=Math.max(inset,Math.max(quarterInset,2*Math.ulp((dir<2?ox:oz)+edge*c)));
        switch (dir) {
            case 0: { // -x face of column `line`
                float x = ox + line * c, z0 = oz + from * c - eps, z1 = oz + to * c + eps;
                wall(x, bottom, z1, x, top, z1, x, top, z0, x, bottom, z0, rgba, rgbaBottom, aux, info, inset);
                break;
            }
            case 1: { // +x face
                float x = ox + (line + 1) * c, z0 = oz + from * c - eps, z1 = oz + to * c + eps;
                wall(x, bottom, z0, x, top, z0, x, top, z1, x, bottom, z1, rgba, rgbaBottom, aux, info, inset);
                break;
            }
            case 2: { // -z face of row `line`
                float z = oz + line * c, x0 = ox + from * c - eps, x1 = ox + to * c + eps;
                wall(x0, bottom, z, x0, top, z, x1, top, z, x1, bottom, z, rgba, rgbaBottom, aux, info, inset);
                break;
            }
            default: { // +z face
                float z = oz + (line + 1) * c, x0 = ox + from * c - eps, x1 = ox + to * c + eps;
                wall(x1, bottom, z, x1, top, z, x0, top, z, x0, bottom, z, rgba, rgbaBottom, aux, info, inset);
                break;
            }
        }
    }

    private static float neighborHeight(Input in, Layer L, int i, int j, int dir) {
        switch (dir) {
            case 0: return heightAt(in, L, i - 1, j);
            case 1: return heightAt(in, L, i + 1, j);
            case 2: return heightAt(in, L, i, j - 1);
            default: return heightAt(in, L, i, j + 1);
        }
    }

    // At a mixed resolution cut the adjacent height used by this mesh
    // can be *higher* than the surface that actually owns the next cell.
    // Close the ground face with its own material, never a sky-colored
    // proxy, projected decal, or duplicated transparent water surface.
    static boolean sealedEdge(int level,boolean wave,int i,int j,int dir) {
        if(level>2&&!wave)return false;
        int along=dir<2?i:j;
        int edge=along+(dir&1);
        if(level>3)return edge==0||edge==CELLS;
        return (edge&((16>>level)-1))==0;
    }
    // A same-tier neighbor in the source cache need not own the
    // pixels next to this tile. In particular, a regular L4 coastal
    // tile can meet a lower, still-published L7 ocean. Interior cuts
    // are already handled by LodSurfaceCut; it cannot back this outer
    // edge. Reuse normal dry ground materials, never a liquid skirt.
    static boolean closedGroundEdge(int level,boolean wave,boolean zoomShelf,int i,int j,int dir){
        if(sealedEdge(level,wave,i,j,dir))return true;
        // L10+ has no internal cut shelf. A visible dry column
        // next to an ordinary 4x4 fallback-mask boundary needs a
        // bank even when the SAME-tier neighbor was just as tall.
        if(!zoomShelf||level<3)return false;
        int edge=(dir<2?i:j)+(dir&1);
        return edge==0||edge==CELLS||(level>=10&&(edge&3)==0);
    }
    private static boolean onChunkBorder(Input in, int i, int j, int dir) {
        return closedGroundEdge(in.level,in.waveEdges,in.captureSides&&in.complete&&!in.flatTerrain,i,j,dir);
    }

    private static boolean known(Input in, int k) {
        return (in.flags[k] & LodTile.KNOWN) != 0 && in.height[k]>0;
    }

    private static int shadeColor(int argb, int shade) {
        int r = ((argb >> 16) & 255) * shade / 255;
        int g = ((argb >> 8) & 255) * shade / 255;
        int b = (argb & 255) * shade / 255;
        return r << 16 | g << 8 | b;
    }

    /** RGB -> little-endian RGBA int (bytes R, G, B, A in memory). */
    private static int rgba(int argb) {
        int r = (argb >> 16) & 255, g = (argb >> 8) & 255, b = argb & 255;
        return 255 << 24 | b << 16 | g << 8 | r;
    }

    /** A top quad at height y with per-corner colors (x0z0, x0z1, x1z1, x1z0). */
    private void top(float x0, float z0, float x1, float z1, float y, int c0, int c1, int c2, int c3, int aux, int info) {
        ensure(6 * VERTEX_BYTES);
        // Split along the diagonal with the smaller brightness difference, as vanilla does, so AO
        // gradients don't show a crease.
        if (lum(c0) + lum(c2) >= lum(c1) + lum(c3)) {
            vertex(x0, y, z0, c0, aux, info);
            vertex(x0, y, z1, c1, aux, info);
            vertex(x1, y, z1, c2, aux, info);
            vertex(x0, y, z0, c0, aux, info);
            vertex(x1, y, z1, c2, aux, info);
            vertex(x1, y, z0, c3, aux, info);
        } else {
            vertex(x0, y, z1, c1, aux, info);
            vertex(x1, y, z1, c2, aux, info);
            vertex(x1, y, z0, c3, aux, info);
            vertex(x0, y, z1, c1, aux, info);
            vertex(x1, y, z0, c3, aux, info);
            vertex(x0, y, z0, c0, aux, info);
        }
        minY = Math.min(minY, (int) Math.floor(y));
        maxY = Math.max(maxY, (int) Math.ceil(y));
    }

    /** A downward-facing quad at height y. */
    private void bottom(float x0, float z0, float x1, float z1, float y, int col, int info) {
        ensure(6 * VERTEX_BYTES);
        vertex(x0, y, z0, col, 0, info);
        vertex(x1, y, z0, col, 0, info);
        vertex(x1, y, z1, col, 0, info);
        vertex(x0, y, z0, col, 0, info);
        vertex(x1, y, z1, col, 0, info);
        vertex(x0, y, z1, col, 0, info);
        minY = Math.min(minY, (int) Math.floor(y));
    }

    private static int lum(int rgba) {
        return (rgba & 255) + ((rgba >> 8) & 255) + ((rgba >> 16) & 255);
    }

    /** A wall quad: v0 and v3 are the bottom vertices, v1 and v2 the top ones. */
    private void wall(float x0, float y0, float z0, float x1, float y1, float z1,
                      float x2, float y2, float z2, float x3, float y3, float z3, int top, int bottom, int aux, int info) {
        wall(x0,y0,z0,x1,y1,z1,x2,y2,z2,x3,y3,z3,top,bottom,aux,info,.01f);
    }
    private void wall(float x0, float y0, float z0, float x1, float y1, float z1,
                      float x2, float y2, float z2, float x3, float y3, float z3, int top, int bottom, int aux, int info, float inset) {
        // A face exactly on +X/+Z belongs to the solid column behind it. Keep
        // rasterized positions inside that owner for BOTH mask lookup and depth
        // reprojection; otherwise a ready neighbor can erase an unready cliff.
        float nx=(y1-y0)*(z2-z0)-(z1-z0)*(y2-y0);
        float nz=(x1-x0)*(y2-y0)-(y1-y0)*(x2-x0);
        if(nx!=0){float d=Math.signum(nx)*inset;x0-=d;x1-=d;x2-=d;x3-=d;}
        else if(nz!=0){float d=Math.signum(nz)*inset;z0-=d;z1-=d;z2-=d;z3-=d;}
        ensure(6 * VERTEX_BYTES);
        vertex(x0, y0, z0, bottom, aux, info);
        vertex(x1, y1, z1, top, aux, info);
        vertex(x2, y2, z2, top, aux, info);
        vertex(x0, y0, z0, bottom, aux, info);
        vertex(x2, y2, z2, top, aux, info);
        vertex(x3, y3, z3, bottom, aux, info);
        minY = Math.min(minY, (int) Math.floor(Math.min(y0, y3)));
        maxY = Math.max(maxY, (int) Math.ceil(Math.max(y1, y2)));
    }

    private void vertex(float x, float y, float z, int rgba, int aux, int info) {
        // Keep corners 0,1,2,5 of the upstream six vertices; preserve its AO diagonal.
        if(indexed){int corner=quadVertex;quadVertex=(quadVertex+1)%6;if(corner==3||corner==4)return;}
        buf.putFloat(x).putFloat(y).putFloat(z).putInt((rgba&0xffffff)|levelBits).putInt(aux).putInt(info);
    }

    private void ensure(int extra) {
        if (buf.remaining() < extra) {
            ByteBuffer n = ByteBuffer.allocate(buf.capacity() * 2).order(ByteOrder.LITTLE_ENDIAN);
            buf.flip();
            n.put(buf);
            buf = n;
        }
    }
}

/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import makamys.neodymium.util.Util;
import makamys.neodymium.renderer.GpuMemoryLedger;
import makamys.neodymium.renderer.GpuBufferBudget;
import org.lwjgl.BufferUtils;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

import static makamys.neodymium.lod.LodDrawSelection.FULL_DRAW_MASK;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL14.GL_DEPTH_COMPONENT24;
import static org.lwjgl.opengl.GL13.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13.glActiveTexture;
import static org.lwjgl.opengl.GL14.glMultiDrawArrays;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL31.*;
import static org.lwjgl.opengl.GL43.GL_TEXTURE_BUFFER_OFFSET_ALIGNMENT;
import static org.lwjgl.opengl.GL43.glTexBufferRange;

/** GPU resources of the LOD renderer: vertex storage, shader, real-chunk mask. Client (GL) thread only. */
public final class LodGpu {
    private static final boolean DEBUG_GL=Boolean.getBoolean("neodymium.lod.debugGl");
    private org.lwjgl.opengl.ARBDebugOutputCallback debugCallback;
    private final makamys.neodymium.lod.TerrainLodShader backdrop=new makamys.neodymium.lod.TerrainLodShader();
    private int uRadialFog,uBackground,uEyeToWorld,uInverseProjection;
    private final org.lwjgl.util.vector.Matrix4f inverseView=new org.lwjgl.util.vector.Matrix4f();
    private final org.lwjgl.util.vector.Matrix4f inverseProjection=new org.lwjgl.util.vector.Matrix4f();
    private final FloatBuffer rotation=BufferUtils.createFloatBuffer(9);
    private final FloatBuffer inverseProjectionData=BufferUtils.createFloatBuffer(16);
    private int depthProgram,depthTex,depthWidth,depthHeight;
    private int uDepthTexture,uDepthMask,uDepthSize,uDepthInverse,uDepthOffset,uDepthAnchor,uDepthCamera,uDepthTransform,uDepthView,uDepthFar;
    private final org.lwjgl.util.vector.Matrix4f depthInverseProjection=new org.lwjgl.util.vector.Matrix4f();
    private final org.lwjgl.util.vector.Matrix4f depthInverseViewProjection=new org.lwjgl.util.vector.Matrix4f();
    public long depthBytes(){return (long)depthWidth*depthHeight*4;}
    public static final int MASK_SIZE = 256;
    private static final int PAGE_VERTICES = 2 << 20; // 48 MiB: growth never copies existing pages.
    private static final int MAX_MESH_VERTICES = Integer.MAX_VALUE / LodMesher.VERTEX_BYTES;
    private static final int MATERIAL_TEXTURE_UNIT = 4;
    static final class Page {
        final int index;
        final LodPageRanges ranges;
        final LodLongMap<OriginGroup> origins=new LodLongMap<>();
        int vbo,vao,materialTexture;
        long trackedBytes;
        Page(int index,int capacity,int vbo,int vao){this.index=index;ranges=new LodPageRanges(capacity);this.vbo=vbo;this.vao=vao;trackedBytes=vbo==0?0:(long)capacity*LodMesher.VERTEX_BYTES;}
    }
    private static final class Allocation {
        final Page page;final int first;
        Allocation(Page page,int first){this.page=page;this.first=first;}
    }
    private final java.util.ArrayList<Page> pages=new java.util.ArrayList<>();
    public int pageCount(){int count=0;for(Page page:pages)if(page!=null)++count;return count;}
    public long pageHeadroomDeferrals;
    public long pageMoves,pageMoveBytes,pageMoveFailures,pagesReleased;
    private java.util.Iterator<LodTile> packingIterator;
    private Page packingSource;
    private LodTile packingTile;
    private long packingRevision=-1;
    private final java.util.BitSet packingBlocked=new java.util.BitSet();
    private final LodPageMove.Transfer pageTransfer=(source,sourceFirst,target,targetFirst,count)->{
        long start=System.nanoTime();
        Page sourcePage=pages.get(source),targetPage=pages.get(target);
        glBindBuffer(GL_COPY_READ_BUFFER,sourcePage.vbo);
        glBindBuffer(GL_COPY_WRITE_BUFFER,targetPage.vbo);
        try{
            copyBoundMesh(sourcePage,sourceFirst,targetPage,targetFirst,count);
        }finally{glBindBuffer(GL_COPY_READ_BUFFER,0);glBindBuffer(GL_COPY_WRITE_BUFFER,0);}
        GpuMemoryLedger.copied((long)count*vertexBytes(),System.nanoTime()-start);
        return GpuBufferBudget.copySucceeded();
    };

    private final boolean optimize=makamys.neodymium.config.Config.lodOptimize;
    private final boolean indexed=optimize && makamys.neodymium.config.Config.lodIndexed && (org.lwjgl.opengl.GLContext.getCapabilities().OpenGL43 || org.lwjgl.opengl.GLContext.getCapabilities().GL_ARB_multi_draw_indirect);
    private final ArrayList<LodTile> resident=new ArrayList<>();
    private int reclaimCursor;
    private final LodFaceRegion drawRegion=new LodFaceRegion();
    private long geometryRevision,cachedGeometryRevision=-1,cachedVisibilityRevision=-1;
    private final LodGpuDrawState drawState=new LodGpuDrawState();
    private boolean originGroupsValid;
    private long groupedVisibilityRevision,groupedMembershipRevision;
    public long originGroupBuilds,originGroupReuses;
    private long trackedVertexBytes;
    private boolean cachedReflected;
    public long commandRegionReuses,commandRegionScans;
    private int cachedGroups,commandMergeFloor;
    private long commandStream, uploadedCommandStream=-1;
    public long commandGroupBuilds,commandGroupReuses;
    static final class OriginGroup {
        final Page owner;
        final int x,z,page;
        final long key;
        final java.util.ArrayList<LodTile> tiles=new java.util.ArrayList<>();
        final java.util.ArrayList<LodTile> partialTiles=new java.util.ArrayList<>();
        final ArrayList<LodTile> waterTiles=new ArrayList<>();
        int members, partialMembers, waterMembers;
        boolean commandsDirty=true, reuseCommands, reflected;
        final LodFaceRegion faceRegion=new LodFaceRegion();
        int[] faceMasks=new int[0], commands=new int[0];
        int words, vertices, quads, commandFirst, streamIndex;
        long stream;

        OriginGroup(Page owner,int x,int z,long key){
            this.owner=owner;this.page=owner.index;this.x=x;this.z=z;this.key=key;
        }
        boolean matches(LodTile tile){
            return tile.gpuVertexCount>0&&tile.gpuPage==page&&tile.gpuAnchorX==x&&tile.gpuAnchorZ==z;
        }
        void add(LodTile tile){
            commandsDirty |= setMember(tiles,members++,tile);
            if(tile.gpuWaterVertices>0)setMember(waterTiles,waterMembers++,tile);
            if(tile.drawCoverageMask!=FULL_DRAW_MASK)commandsDirty |= setMember(partialTiles,partialMembers++,tile);
        }
        void finishGrouping(){
            commandsDirty |= trim(tiles,members);
            trim(waterTiles,waterMembers);
            commandsDirty |= trim(partialTiles,partialMembers);
        }
        private static boolean setMember(ArrayList<LodTile> list,int index,LodTile tile){
            if(index==list.size()){list.add(tile);return true;}
            if(list.get(index)==tile)return false;
            list.set(index,tile);
            return true;
        }
        private static boolean trim(ArrayList<LodTile> list,int size){
            if(list.size()==size)return false;
            boolean shrink=list.size()>Math.max(64,size*4);
            list.subList(size,list.size()).clear();
            if(shrink)list.trimToSize();
            return true;
        }
    }
    private final java.util.ArrayList<OriginGroup> originPool=new java.util.ArrayList<>();
    private final ArrayList<OriginGroup> previousOrigins=new ArrayList<>();
    private int groupedTileCount;
    private int originCount;
    private int indirectDrawCount,cachedVertices,maxCommandQuads;
    public int submittedVertices,submittedDraws;
    private int quadEbo,quadCapacity,indirect,indirectWords;
    private IntBuffer drawCommands;
    private long lastMutation,lastMaintenance;
    public long commandBuilds,commandReuses,compactions,deferredUploads;
    public long reclaimedMeshes,reclaimedMeshBytes;
    public boolean indexed(){return indexed;}
    private boolean packedMaterials;
    private int materialAlignment,uQuadMaterials;
    boolean packedMaterials(){return packedMaterials;}
    int vertexBytes(){return packedMaterials?LodMesher.PACKED_VERTEX_BYTES+LodMesher.QUAD_MATERIAL_BYTES/4:LodMesher.VERTEX_BYTES;}
    public int triangleCount(int vertices){return indexed?vertices/2:vertices/3;}
    public long indexBytes(){return (long)quadCapacity*6*2;}
    public long commandBytes(){return (long)indirectWords*4;}
    public long commandCacheBytes(){
        long words=0;
        for(OriginGroup group:originPool)words+=group.commands.length+group.faceMasks.length;
        return words*Integer.BYTES;
    }
    private int program;
    private int uFallbackMask,uFallbackRect,uWaterSurfacePass,uOpaqueDepth;
    public long partialParentDraws;
    private int uModelView, uProj, uRenderOffset, uFogColor, uFogStartEnd, uFogMode, uFogDensity, uSkyLight,
            uMask, uAnchorChunk, uCamChunk, uFogEnabled, uAtlas, uIcons, uRealFar, uLightmap,
            uFlatTerrain, uFlatTextureEnd, uWaterYOffset;

    // Icon table: per texture icon its atlas rectangle and average colors (see LodColors)
    private int iconTex;
    private int iconTexVersion = -1;

    private int vao; // Attribute-free VAO for the full-screen passes.
    private int capacity;   // in vertices
    private int used;       // in vertices

    private int maskTex;
    final byte[] mask = new byte[MASK_SIZE * MASK_SIZE];
    boolean maskDirty = true;
    private final ByteBuffer maskBuf = BufferUtils.createByteBuffer(MASK_SIZE * MASK_SIZE);

    private ByteBuffer staging = BufferUtils.createByteBuffer(256 * 1024);
    private IntBuffer firsts = BufferUtils.createIntBuffer(4096);
    private IntBuffer counts = BufferUtils.createIntBuffer(4096);
    private final FloatBuffer projBuf = BufferUtils.createFloatBuffer(16);

    public boolean init() {
        if(DEBUG_GL && org.lwjgl.opengl.GLContext.getCapabilities().GL_ARB_debug_output){
            debugCallback=new org.lwjgl.opengl.ARBDebugOutputCallback((source,type,id,severity,message)->{
                if(type==org.lwjgl.opengl.ARBDebugOutput.GL_DEBUG_TYPE_ERROR_ARB
                        ||type==org.lwjgl.opengl.ARBDebugOutput.GL_DEBUG_TYPE_UNDEFINED_BEHAVIOR_ARB
                        ||severity==org.lwjgl.opengl.ARBDebugOutput.GL_DEBUG_SEVERITY_HIGH_ARB)
                    System.err.println("[LOD GL] type="+type+" id="+id+" severity="+severity+" "+message);
            });
            glEnable(org.lwjgl.opengl.ARBDebugOutput.GL_DEBUG_OUTPUT_SYNCHRONOUS_ARB);
            if(org.lwjgl.opengl.GLContext.getCapabilities().OpenGL43)glEnable(org.lwjgl.opengl.GL43.GL_DEBUG_OUTPUT);
            org.lwjgl.opengl.ARBDebugOutput.glDebugMessageCallbackARB(debugCallback);
        }
        packedMaterials=indexed&&org.lwjgl.opengl.GLContext.getCapabilities().OpenGL43
                &&glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE)>=MAX_MESH_VERTICES/4;
        if(packedMaterials)materialAlignment=Math.max(1,glGetInteger(GL_TEXTURE_BUFFER_OFFSET_ALIGNMENT));
        program = compile("lod",packedMaterials);
        if(program==0&&packedMaterials){packedMaterials=false;program=compile("lod",false);}
        if (program == 0)
            return false;
        depthProgram=compile("lod-depth");
        if(depthProgram==0){glDeleteProgram(program);program=0;return false;}
        uDepthTexture=glGetUniformLocation(depthProgram,"lodDepth");uDepthMask=glGetUniformLocation(depthProgram,"mask");
        uDepthSize=glGetUniformLocation(depthProgram,"size");uDepthInverse=glGetUniformLocation(depthProgram,"inverseLodViewProjection");
        uDepthOffset=glGetUniformLocation(depthProgram,"renderOffset");uDepthAnchor=glGetUniformLocation(depthProgram,"anchorChunk");
        uDepthCamera=glGetUniformLocation(depthProgram,"camChunk");uDepthTransform=glGetUniformLocation(depthProgram,"nativeTransform");
        uDepthView=glGetUniformLocation(depthProgram,"inverseViewDepth");uDepthFar=glGetUniformLocation(depthProgram,"realFar");
        uModelView = glGetUniformLocation(program, "modelView");
        uProj = glGetUniformLocation(program, "proj");
        uRenderOffset = glGetUniformLocation(program, "renderOffset");
        uFogColor = glGetUniformLocation(program, "fogColor");
        uFogStartEnd = glGetUniformLocation(program, "fogStartEnd");
        uFogMode = glGetUniformLocation(program, "fogMode");
        uFogDensity = glGetUniformLocation(program, "fogDensity");
        uFogEnabled = glGetUniformLocation(program, "fogEnabled");
        uSkyLight = glGetUniformLocation(program, "skyLight");
        uMask = glGetUniformLocation(program, "mask");
        uAnchorChunk = glGetUniformLocation(program, "anchorChunk");
        uCamChunk = glGetUniformLocation(program, "camChunk");
        uRealFar = glGetUniformLocation(program, "realFar");
        uFlatTerrain = glGetUniformLocation(program, "flatTerrain");
        uFlatTextureEnd = glGetUniformLocation(program, "flatTextureEnd");
        uWaterYOffset = glGetUniformLocation(program, "waterYOffset");
        uRadialFog = glGetUniformLocation(program, "radialFog");
        uBackground=glGetUniformLocation(program,"background");
        uWaterSurfacePass=glGetUniformLocation(program,"waterSurfacePass");
        uOpaqueDepth=glGetUniformLocation(program,"opaqueDepth");
        uFallbackMask=glGetUniformLocation(program,"fallbackMask");uFallbackRect=glGetUniformLocation(program,"fallbackRect");
        uEyeToWorld=glGetUniformLocation(program,"eyeToWorld");
        uInverseProjection=glGetUniformLocation(program,"inverseProjection");
        uAtlas = glGetUniformLocation(program, "atlas");
        uIcons = glGetUniformLocation(program, "icons");
        uLightmap = glGetUniformLocation(program, "lightmap");
        if(packedMaterials)uQuadMaterials=glGetUniformLocation(program,"quadMaterials");
        iconTex = glGenTextures();

        vao = glGenVertexArrays();

        maskTex = glGenTextures();
        int prev = glGetInteger(GL_TEXTURE_BINDING_2D);
        glBindTexture(GL_TEXTURE_2D, maskTex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, MASK_SIZE, MASK_SIZE, 0, GL_RED, GL_UNSIGNED_BYTE, (ByteBuffer) null);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glBindTexture(GL_TEXTURE_2D, prev);
        maskDirty = true;
        return true;
    }

    private void setupVao(Page page) {
        glBindVertexArray(page.vao);
        glBindBuffer(GL_ARRAY_BUFFER, page.vbo);
        glEnableVertexAttribArray(0);
        int stride=positionStride();
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, true, stride, 12);
        if(!packedMaterials){
            glEnableVertexAttribArray(2);
            glVertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, true, stride, 16);
            glEnableVertexAttribArray(3);
            glVertexAttribIPointer(3, 1, GL_UNSIGNED_INT, stride, 20);
        }
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        if(packedMaterials){
            int oldTexture=glGetInteger(GL_TEXTURE_BINDING_BUFFER);
            glBindTexture(GL_TEXTURE_BUFFER,page.materialTexture);
            glTexBufferRange(GL_TEXTURE_BUFFER,GL_RG32UI,page.vbo,materialOffset(page.ranges.capacity),materialBytes(page.ranges.capacity));
            glBindTexture(GL_TEXTURE_BUFFER,oldTexture);
        }
    }

    private static int compile(String name) {
        return compile(name,false);
    }

    private static int compile(String name,boolean packedMaterials) {
        String vertex=Util.readFile("shaders/"+name+".vert");
        if(packedMaterials){
            int eol=vertex.indexOf('\n')+1;
            vertex=vertex.substring(0,eol)+"#define PACKED_MATERIALS\n"+vertex.substring(eol);
        }
        int vs = shader(GL_VERTEX_SHADER, vertex);
        int fs = shader(GL_FRAGMENT_SHADER, Util.readFile("shaders/"+name+".frag"));
        if (vs == 0 || fs == 0){
            if(vs!=0)glDeleteShader(vs);
            if(fs!=0)glDeleteShader(fs);
            return 0;
        }
        int p = glCreateProgram();
        glAttachShader(p, vs);
        glAttachShader(p, fs);
        glBindAttribLocation(p, 0, "aPos");
        glBindAttribLocation(p, 1, "aColor");
        glBindAttribLocation(p, 2, "aAux");
        glBindAttribLocation(p, 3, "aInfo");
        glLinkProgram(p);
        glDeleteShader(vs);
        glDeleteShader(fs);
        if (glGetProgrami(p, GL_LINK_STATUS) == 0) {
            System.out.println("[Neodymium LOD] Error linking shader: " + glGetProgramInfoLog(p, 1024));
            glDeleteProgram(p);
            return 0;
        }
        return p;
    }

    private static int shader(int type, String src) {
        int s = glCreateShader(type);
        glShaderSource(s, src);
        glCompileShader(s);
        if (glGetShaderi(s, GL_COMPILE_STATUS) == 0) {
            System.out.println("[Neodymium LOD] Error compiling shader: " + glGetShaderInfoLog(s, 1024));
            glDeleteShader(s);
            return 0;
        }
        return s;
    }

    public void destroy() {
        if(debugCallback!=null){org.lwjgl.opengl.ARBDebugOutput.glDebugMessageCallbackARB(null);debugCallback=null;}
        backdrop.close();
        if(depthProgram!=0)glDeleteProgram(depthProgram);
        if(depthTex!=0)glDeleteTextures(depthTex);
        depthProgram=depthTex=depthWidth=depthHeight=0;
        if(quadEbo!=0)glDeleteBuffers(quadEbo);if(indirect!=0)glDeleteBuffers(indirect);
        for(LodTile tile:resident)tile.gpuResidentIndex=-1;
        resident.clear();reclaimCursor=0;clearOriginGroups();
        drawState.clear();
        packingIterator=null;packingSource=null;packingTile=null;packingBlocked.clear();packingRevision=-1;
        if (program != 0)
            glDeleteProgram(program);
        if (vao != 0)
            glDeleteVertexArrays(vao);
        for(Page page:pages)if(page!=null)retirePage(page);
        pages.clear();trackedVertexBytes=0;
        if (maskTex != 0)
            glDeleteTextures(maskTex);
        if (iconTex != 0)
            glDeleteTextures(iconTex);
        iconTex = 0;
        iconTexVersion = -1;
        program = vao = maskTex = 0;
        used = capacity = 0;
    }

    public long usedBytes() {
        return (long)used*vertexBytes();
    }

    public long capacityBytes() {
        return trackedVertexBytes;
    }

    private int positionStride(){return packedMaterials?LodMesher.PACKED_VERTEX_BYTES:LodMesher.VERTEX_BYTES;}

    private static long materialBytes(int vertices){return (long)(vertices/4)*LodMesher.QUAD_MATERIAL_BYTES;}

    private long materialOffset(int capacity){
        long positions=(long)capacity*LodMesher.PACKED_VERTEX_BYTES;
        return ((positions+materialAlignment-1)/materialAlignment)*materialAlignment;
    }

    private long pageBytes(int vertices){
        return packedMaterials?materialOffset(vertices)+materialBytes(vertices):(long)vertices*LodMesher.VERTEX_BYTES;
    }

    private void copyBoundMesh(Page source,int sourceFirst,Page target,int targetFirst,int count){
        int stride=positionStride();
        glCopyBufferSubData(GL_COPY_READ_BUFFER,GL_COPY_WRITE_BUFFER,(long)sourceFirst*stride,(long)targetFirst*stride,(long)count*stride);
        if(packedMaterials)glCopyBufferSubData(GL_COPY_READ_BUFFER,GL_COPY_WRITE_BUFFER,
                materialOffset(source.ranges.capacity)+materialBytes(sourceFirst),
                materialOffset(target.ranges.capacity)+materialBytes(targetFirst),materialBytes(count));
    }

    /** Uploads a built mesh for a tile, replacing its previous mesh. */
    public boolean upload(LodTile t, LodMesher.Result r) {

        if(r.vertexCount==0){
            removeResident(t);
            t.gpuFirstVertex=Integer.MAX_VALUE;
            publishLayout(t,r);
            return true;
        }
        if(packedMaterials!=r.packedMaterials)throw new IllegalArgumentException("LOD mesh layout does not match the arena");
        Allocation allocation=allocate(r.vertexCount);
        if(allocation==null){++deferredUploads;return false;}
        try{
            if(staging.capacity()<r.dataLength)staging=BufferUtils.createByteBuffer(Integer.highestOneBit(r.dataLength)<<1);
            staging.clear();staging.put(r.data,0,r.dataLength);staging.flip();
            glBindBuffer(GL_ARRAY_BUFFER,allocation.page.vbo);
            int stride=positionStride(),positionBytes=r.vertexCount*stride;
            staging.limit(positionBytes);
            glBufferSubData(GL_ARRAY_BUFFER,(long)allocation.first*stride,staging);
            if(packedMaterials){
                staging.limit(r.dataLength).position(positionBytes);
                glBufferSubData(GL_ARRAY_BUFFER,materialOffset(allocation.page.ranges.capacity)+materialBytes(allocation.first),staging);
            }
            glBindBuffer(GL_ARRAY_BUFFER,0);checkGl("upload");
        }catch(RuntimeException error){
            freeRange(allocation.page,allocation.first,r.vertexCount);throw error;
        }
        // A page-local compaction may have moved the old mesh while allocating.
        // Publish the new page/address only after the replacement upload succeeds.
        removeResident(t);t.gpuPage=allocation.page.index;
        t.gpuFirstVertex=allocation.first;t.gpuVertexCount=r.vertexCount;
        publishLayout(t,r);
        t.gpuResidentIndex=resident.size();resident.add(t);lastMutation=System.currentTimeMillis();return true;
    }
    private void publishLayout(LodTile t,LodMesher.Result r){
        boolean waterMembershipChanged = (t.gpuWaterVertices > 0) != (r.waterSurfaceVertices > 0);
        t.gpuWaterVertices = r.waterSurfaceVertices;
        t.gpuFaceCounts=r.faceCounts;++t.gpuLayoutRevision;++geometryRevision;
        t.publishMeshBounds(r.anchorX,r.anchorZ,r.minY,r.maxY,r.bounds);
        drawState.changed(t,waterMembershipChanged);
    }
    /** Frees only this tile's range; empty pages retire behind a GPU fence. */
    public void release(LodTile t){
        removeResident(t);
        ++geometryRevision;
        drawState.changed(t);
    }
    private void removeResident(LodTile t){
        if(t.gpuResidentIndex>=0){
            int index=t.gpuResidentIndex,last=resident.size()-1;
            LodTile moved=resident.remove(last);
            if(index!=last){resident.set(index,moved);moved.gpuResidentIndex=index;}
            t.gpuResidentIndex=-1;
            lastMutation=System.currentTimeMillis();
        }
        if(t.gpuFirstVertex>=0&&t.gpuFirstVertex!=Integer.MAX_VALUE&&t.gpuVertexCount>0)
            freeRange(pages.get(t.gpuPage),t.gpuFirstVertex,t.gpuVertexCount);
        t.gpuFirstVertex=-1;t.gpuVertexCount=0;t.gpuPage=-1;
    }

    /** Release cached vertex ranges only after a pending upload encounters pressure. */
    void reclaimInactiveMeshes(int requestedVertices,long deadline,Predicate<LodTile> pinned){
        if(requestedVertices<=0||requestedVertices>MAX_MESH_VERTICES||System.nanoTime()>=deadline)return;
        if(pageFitsBudget(Math.max(PAGE_VERTICES,requestedVertices)))return;
        for(Page page:pages)if(page!=null&&page.ranges.largestFree()>=requestedVertices)return;
        long reclaimed=0,target=Math.max(4L<<20,(long)requestedVertices*vertexBytes());
        int checks=Math.min(1024,resident.size());
        while(checks-->0&&!resident.isEmpty()&&reclaimed<target&&System.nanoTime()<deadline){
            if(reclaimCursor>=resident.size())reclaimCursor=0;
            LodTile tile=resident.get(reclaimCursor);
            if(pinned.test(tile)){++reclaimCursor;continue;}
            long bytes=(long)tile.gpuVertexCount*vertexBytes();
            release(tile);
            tile.meshedVersion=-1;
            tile.meshGood=tile.meshComplete=false;
            tile.gpuFaceCounts=null;
            tile.publishMeshBounds(0,0,0,0,null);
            reclaimed+=bytes;
            ++reclaimedMeshes;reclaimedMeshBytes+=bytes;
        }
    }
    private Allocation allocate(int count){
        if(count<=0||count>MAX_MESH_VERTICES)return null;
        for(Page page:pages)if(page!=null){int first=page.ranges.allocate(count);if(first>=0){used+=count;return new Allocation(page,first);}}
        Page added=createPage(Math.max(PAGE_VERTICES,count));
        if(added!=null){int first=added.ranges.allocate(count);used+=count;return new Allocation(added,first);}
        // At budget pressure, repack one bounded page, never the entire arena.
        Page candidate=null;
        if(optimize)for(Page page:pages)if(page!=null&&page.ranges.capacity-page.ranges.used()>=count
                &&(candidate==null||page.ranges.used()<candidate.ranges.used()))candidate=page;
        if(candidate!=null&&compact(candidate)){
            int first=candidate.ranges.allocate(count);if(first>=0){used+=count;return new Allocation(candidate,first);}
        }
        return null;
    }
    private boolean pageFitsBudget(int vertices){
        long headroom=pageCount()==0?0:Math.min(pageBytes(PAGE_VERTICES),GpuMemoryLedger.budgetBytes()/16);
        return pageBytes(vertices)+headroom<=GpuMemoryLedger.availableBytes();
    }
    private Page createPage(int vertices){
        if(!pageFitsBudget(vertices)){++pageHeadroomDeferrals;return null;}
        long bytes=pageBytes(vertices);
        int buffer=GpuBufferBudget.create(GpuMemoryLedger.Kind.LOD_VERTEX,GL_ARRAY_BUFFER,bytes,GL_STATIC_DRAW);
        if(buffer==0)return null;
        int id=0;while(id<pages.size()&&pages.get(id)!=null)++id;
        Page page=new Page(id,vertices,buffer,0);
        page.trackedBytes=bytes;
        try{
            page.vao=glGenVertexArrays();if(page.vao==0)throw new IllegalStateException("Could not create LOD page VAO");
            if(packedMaterials){
                page.materialTexture=glGenTextures();
                if(page.materialTexture==0)throw new IllegalStateException("Could not create LOD material texture");
            }
            setupVao(page);
        }catch(RuntimeException error){
            retirePage(page);throw error;
        }
        if(id==pages.size())pages.add(page);else pages.set(id,page);
        capacity+=vertices;trackedVertexBytes+=bytes;return page;
    }
    private void freeRange(Page page,int first,int count){
        page.ranges.release(first,count);used-=count;
        retireEmptyPage(page);
    }
    private void retireEmptyPage(Page page){
        if(page.ranges.used()==0){
            retirePage(page);
            capacity-=page.ranges.capacity;trackedVertexBytes-=page.trackedBytes;pages.set(page.index,null);++geometryRevision;++pagesReleased;
        }
    }

    private static void retirePage(Page page){
        if(page.vao!=0)glDeleteVertexArrays(page.vao);
        if(page.materialTexture!=0)glDeleteTextures(page.materialTexture);
        GpuBufferBudget.retire(GpuMemoryLedger.Kind.LOD_VERTEX,page.vbo,page.trackedBytes);
    }
    /** Transactional compaction of one page. Every other page keeps its buffer and addresses. */
    private boolean compact(Page page){
        long bytes=pageBytes(page.ranges.capacity);
        int next=GpuBufferBudget.create(GpuMemoryLedger.Kind.LOD_VERTEX,GL_COPY_WRITE_BUFFER,bytes,GL_STATIC_DRAW);if(next==0)return false;
        java.util.List<LodTile> live=new java.util.ArrayList<>();
        for(LodTile tile:resident)if(tile.gpuPage==page.index)live.add(tile);
        live.sort(java.util.Comparator.comparingInt(t->t.gpuFirstVertex));
        glBindBuffer(GL_COPY_READ_BUFFER,page.vbo);int cursor=0;long copyStart=System.nanoTime();
        for(LodTile tile:live){
            copyBoundMesh(page,tile.gpuFirstVertex,page,cursor,tile.gpuVertexCount);
            cursor+=tile.gpuVertexCount;
        }
        glBindBuffer(GL_COPY_READ_BUFFER,0);glBindBuffer(GL_COPY_WRITE_BUFFER,0);
        GpuMemoryLedger.copied((long)cursor*vertexBytes(),System.nanoTime()-copyStart);
        if(!GpuBufferBudget.copySucceeded()){GpuBufferBudget.retire(GpuMemoryLedger.Kind.LOD_VERTEX,next,bytes);return false;}
        cursor=0;for(LodTile tile:live){
            if(tile.gpuFirstVertex!=cursor){tile.gpuFirstVertex=cursor;drawState.changed(tile);}
            cursor+=tile.gpuVertexCount;
        }
        GpuBufferBudget.retire(GpuMemoryLedger.Kind.LOD_VERTEX,page.vbo,page.trackedBytes);
        page.vbo=next;page.trackedBytes=bytes;page.ranges.packed(cursor);setupVao(page);++geometryRevision;++compactions;return true;
    }
    /** Evacuate sparse pages without allocating storage. One mesh (at most 4 MiB) per call. */
    public void maintain(long deadline){
        if(!optimize||pageCount()<2||(long)used*4>=(long)capacity*3||System.nanoTime()>=deadline)return;
        if(packingRevision!=geometryRevision){packingIterator=null;packingSource=null;packingTile=null;packingBlocked.clear();packingRevision=geometryRevision;}
        Page source=null;
        for(Page page:pages)if(page!=null&&!packingBlocked.get(page.index)&&page.ranges.used()>0
                &&(source==null||(long)page.ranges.used()*source.ranges.capacity<(long)source.ranges.used()*page.ranges.capacity
                ||(long)page.ranges.used()*source.ranges.capacity==(long)source.ranges.used()*page.ranges.capacity&&page.index>source.index))source=page;
        if(source==null)return;
        if(source!=packingSource||packingIterator==null){packingSource=source;packingTile=null;packingIterator=resident.iterator();}
        for(int checked=0;checked<128&&System.nanoTime()<deadline;++checked){
            if(packingTile==null&&!packingIterator.hasNext()){packingBlocked.set(source.index);packingSource=null;packingIterator=null;return;}
            LodTile tile=packingTile!=null?packingTile:packingIterator.next();packingTile=null;int count=tile.gpuVertexCount;
            if(tile.gpuPage!=source.index||(long)count*vertexBytes()>(4<<20))continue;
            Page target=null;
            for(Page page:pages)if(page!=null&&page!=source&&page.ranges.largestFree()>=count
                    &&((long)page.ranges.used()*source.ranges.capacity>(long)source.ranges.used()*page.ranges.capacity
                    ||(long)page.ranges.used()*source.ranges.capacity==(long)source.ranges.used()*page.ranges.capacity&&page.index<source.index)
                    &&(target==null||(long)page.ranges.used()*target.ranges.capacity>(long)target.ranges.used()*page.ranges.capacity))target=page;
            if(target==null)continue;
            if(System.nanoTime()>=deadline){packingTile=tile;return;}
            if(!LodPageMove.move(tile,source.index,source.ranges,target.index,target.ranges,pageTransfer)){++pageMoveFailures;return;}
            drawState.changed(tile);++geometryRevision;++pageMoves;pageMoveBytes+=(long)count*vertexBytes();
            retireEmptyPage(source);packingRevision=geometryRevision;return;
        }
    }
    private void ensureQuadIndices(int quads){
        if(quadCapacity>=quads)return;
        quadCapacity=Math.max(256,Integer.highestOneBit(Math.max(1,quads-1))<<1);
        java.nio.ShortBuffer ids=BufferUtils.createShortBuffer(quadCapacity*6);
        for(int q=0;q<quadCapacity;q++){int b=q*4;ids.put((short)b).put((short)(b+1)).put((short)(b+2)).put((short)b).put((short)(b+2)).put((short)(b+3));}ids.flip();
        if(quadEbo==0)quadEbo=glGenBuffers();
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,quadEbo);glBufferData(GL_ELEMENT_ARRAY_BUFFER,ids,GL_STATIC_DRAW);glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,0);
    }
    private static int faceMask(LodTile tile,float x,float y,float z){
        float[] b=tile.gpuBounds;if(b==null)return 127;
        int mask=127;float eps=0.01f;
        if(y<b[1]-eps)mask&=~1;if(y>b[4]+eps)mask&=~(1<<5);
        if(x>b[3]+eps)mask&=~(1<<1);if(x<b[0]-eps)mask&=~(1<<2);
        if(z>b[5]+eps)mask&=~(1<<3);if(z<b[2]-eps)mask&=~(1<<4);
        return mask;
    }
    /** Split/merge consecutive ranges while keeping every local index within 16 bits. */
    private void appendRange(int first,int count){
        while(count>0){
            if(indirectDrawCount>commandMergeFloor){
                int last=(indirectDrawCount-1)*5,previous=drawCommands.get(last)/6*4;
                if(drawCommands.get(last+3)+previous==first && previous<65536){
                    int join=Math.min(count,65536-previous);
                    drawCommands.put(last,(previous+join)/4*6);maxCommandQuads=Math.max(maxCommandQuads,(previous+join)/4);
                    first+=join;count-=join;continue;
                }
            }
            int take=Math.min(count,65536);
            ensureCommandRoom(5);
            drawCommands.put(take/4*6).put(1).put(0).put(first).put(0);++indirectDrawCount;
            maxCommandQuads=Math.max(maxCommandQuads,take/4);first+=take;count-=take;
        }
    }
    private void ensureCommandRoom(int words){
        if(drawCommands.remaining()>=words)return;
        int required=drawCommands.position()+words;
        IntBuffer larger=BufferUtils.createIntBuffer(Integer.highestOneBit(required-1)<<1);
        drawCommands.flip();
        larger.put(drawCommands);
        drawCommands=larger;
    }
    private void clearOriginGroups(){
        originGroupsValid=false;
        for(Page page:pages)if(page!=null)page.origins.clear();
        previousOrigins.clear();
        originPool.clear();
        groupedTileCount=0;
        originCount=0;
    }
    private void groupOrigins(List<LodTile> tiles){
        for(OriginGroup group:originPool){
            previousOrigins.add(group);
            group.members=group.partialMembers=group.waterMembers=0;
        }
        originPool.clear();
        groupedTileCount=0;
        OriginGroup group=null;
        for(LodTile tile:tiles){
            if(tile.gpuVertexCount<=0){drawState.assign(tile,null);continue;}
            if(group==null||!group.matches(tile)){
                Page page=pages.get(tile.gpuPage);
                long key=LodMath.chunkKey(tile.gpuAnchorX,tile.gpuAnchorZ);
                group=page.origins.get(key);
                if(group==null){
                    group=new OriginGroup(page,tile.gpuAnchorX,tile.gpuAnchorZ,key);
                    page.origins.put(key,group);
                }
            }
            if(group.members==0)originPool.add(group);
            group.add(tile);
            drawState.assign(tile,group);
            ++groupedTileCount;
        }
        for(OriginGroup previous:previousOrigins)if(previous.members==0)previous.owner.origins.remove(previous.key);
        previousOrigins.clear();
        originCount=originPool.size();
        for(OriginGroup active:originPool)active.finishGrouping();
    }
    private void prepareGroups(List<LodTile> tiles,long visibilityRevision){
        boolean sameVisibility=originGroupsValid&&groupedVisibilityRevision==visibilityRevision;
        if(sameVisibility&&groupedMembershipRevision==drawState.membershipRevision){
            ++originGroupReuses;
            return;
        }
        if(!sameVisibility)drawState.forgetVisibleTiles();
        groupOrigins(tiles);originGroupsValid=true;
        groupedVisibilityRevision=visibilityRevision;
        groupedMembershipRevision=drawState.membershipRevision;++originGroupBuilds;
    }
    private void cacheDrawRegion(double x,float y,double z,boolean reflected,long visibilityRevision){
        // Exact stationary poses can reuse their face masks without proving a
        // whole camera interval on every terrain upload. Build that proof on motion.
        boolean moving=!reflected&&!drawRegion.samePose(x,y,z);
        drawRegion.reset(x,y,z,moving);
        if(moving){
            ++commandRegionScans;
            for(OriginGroup group:originPool)for(LodTile tile:group.tiles)
                drawRegion.include(tile.gpuBounds,tile.gpuAnchorX,tile.gpuAnchorZ);
        }
        cachedGeometryRevision=drawState.geometryRevision;cachedVisibilityRevision=visibilityRevision;cachedReflected=reflected;
    }
    private void prepareDraws(double x,float y,double z,boolean reflected,long visibilityRevision){
        if(DEBUG_GL)for(OriginGroup group:originPool)for(LodTile tile:group.tiles){
            if(tile.gpuPage<0||tile.gpuPage>=pages.size()||pages.get(tile.gpuPage)==null||tile.gpuFirstVertex<0||tile.gpuVertexCount<0
                    ||(long)tile.gpuFirstVertex+tile.gpuVertexCount>pages.get(tile.gpuPage).ranges.capacity)
                throw new IllegalStateException("LOD GPU range outside arena: "+tile.key+" first="+tile.gpuFirstVertex+" count="+tile.gpuVertexCount+" capacity="+capacity);
            if(tile.gpuFaceCounts!=null){int sum=0;for(int count:tile.gpuFaceCounts){if(count<0||(count&3)!=0)throw new IllegalStateException("Invalid LOD face count");sum+=count;}
                if(sum!=tile.gpuVertexCount)throw new IllegalStateException("LOD face ranges do not cover mesh");}
        }
        if(!assembleDrawCommands(x,y,z,reflected,visibilityRevision))return;
        ensureQuadIndices(maxCommandQuads);
        if(indirect==0)indirect=glGenBuffers();
        glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,indirect);
        glBufferData(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,drawCommands,GL_STATIC_DRAW);
        glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,0);
        checkGl("draw commands");
        uploadedCommandStream=commandStream;
    }

    /** Pack the current group order from CPU-cached ranges. A mesh mutation
     * invalidates its own group through LodGpuDrawState. */
    private boolean assembleDrawCommands(double x,float y,double z,boolean reflected,long visibilityRevision){
        if(uploadedCommandStream==commandStream&&cachedVisibilityRevision==visibilityRevision&&cachedGeometryRevision==drawState.geometryRevision
                &&cachedReflected==reflected&&(reflected||drawRegion.contains(x,y,z))){
            ++commandReuses;++commandRegionReuses;return false;
        }
        boolean same=uploadedCommandStream==commandStream&&cachedGroups==originCount;
        for(int i=0;i<originCount;++i){
            OriginGroup group=originPool.get(i);
            group.reuseCommands=canReuseCommands(group,x,y,z,reflected);
            same &= group.reuseCommands&&group.stream==commandStream&&group.streamIndex==i;
        }
        cacheDrawRegion(x,y,z,reflected,visibilityRevision);
        if(same){++commandReuses;return false;}

        ++commandBuilds;
        ++commandStream;
        cachedGroups=originCount;
        int estimate=groupedTileCount*35;
        if(drawCommands==null||drawCommands.capacity()<estimate)
            drawCommands=BufferUtils.createIntBuffer(Math.max(256,Integer.highestOneBit(Math.max(1,estimate-1))<<1));
        drawCommands.clear();indirectDrawCount=0;cachedVertices=0;maxCommandQuads=1;
        for(int i=0;i<originCount;++i){
            OriginGroup group=originPool.get(i);
            group.commandFirst=commandMergeFloor=indirectDrawCount;
            if(group.reuseCommands){
                ensureCommandRoom(group.words);
                drawCommands.put(group.commands,0,group.words);
                indirectDrawCount+=group.words/5;
                maxCommandQuads=Math.max(maxCommandQuads,group.quads);
                ++commandGroupReuses;
            }else{
                buildGroupCommands(group,x,y,z,reflected);
                ++commandGroupBuilds;
            }
            cachedVertices+=group.vertices;
            group.stream=commandStream;group.streamIndex=i;
        }
        drawCommands.flip();indirectWords=drawCommands.remaining();
        return true;
    }

    private static boolean canReuseCommands(OriginGroup group,double x,float y,double z,boolean reflected){
        if(group.commandsDirty||group.reflected!=reflected)return false;
        if(reflected||group.faceRegion.contains(x,y,z))return true;
        for(int i=0;i<group.tiles.size();++i){
            if(group.faceMasks[i]!=faceMask(group.tiles.get(i),(float)(x-group.x),y,(float)(z-group.z)))return false;
        }
        cacheGroupPose(group,x,y,z);
        return true;
    }

    private void buildGroupCommands(OriginGroup group,double x,float y,double z,boolean reflected){
        int start=drawCommands.position(),previousMax=maxCommandQuads;
        float localX=(float)(x-group.x),localZ=(float)(z-group.z);
        group.faceMasks=resizeCache(group.faceMasks,group.tiles.size());
        group.vertices=0;maxCommandQuads=1;
        for(int i=0;i<group.tiles.size();++i){
            LodTile tile=group.tiles.get(i);
            int mask=reflected?127:faceMask(tile,localX,y,localZ);
            group.faceMasks[i]=mask;
            if(tile.drawCoverageMask!=FULL_DRAW_MASK){
                maxCommandQuads=Math.max(maxCommandQuads,Math.min(16384,tile.gpuVertexCount/4));
            }else if(tile.gpuFaceCounts==null){
                appendRange(tile.gpuFirstVertex,tile.gpuVertexCount);group.vertices+=tile.gpuVertexCount;
            }else{
                int at=tile.gpuFirstVertex;
                for(int part=0;part<7;++part){
                    int count=tile.gpuFaceCounts[part];
                    int skip = part == 0 ? tile.gpuWaterVertices : 0;
                    if((mask&(1<<part))!=0&&count>skip){appendRange(at+skip,count-skip);group.vertices+=count-skip;}
                    at+=count;
                }
            }
        }
        group.words=drawCommands.position()-start;
        group.commands=resizeCache(group.commands,group.words);
        drawCommands.get(start,group.commands,0,group.words);
        group.quads=maxCommandQuads;maxCommandQuads=Math.max(previousMax,maxCommandQuads);
        group.reflected=reflected;group.commandsDirty=false;
        cacheGroupPose(group,x,y,z);
    }

    private static int[] resizeCache(int[] cache,int length){
        if(length<=cache.length&&cache.length<=Math.max(64,length*4))return cache;
        return new int[Math.max(16,Integer.highestOneBit(Math.max(1,length-1))<<1)];
    }

    private static void cacheGroupPose(OriginGroup group,double x,float y,double z){
        boolean moving=!group.reflected&&!group.faceRegion.samePose(x,y,z);
        group.faceRegion.reset(x,y,z,moving);
        if(moving)for(LodTile tile:group.tiles)group.faceRegion.include(tile.gpuBounds,group.x,group.z);
    }
    private static void checkGl(String phase){
        if(!DEBUG_GL)return;
        int error=glGetError();if(error!=GL_NO_ERROR)throw new IllegalStateException("LOD GL error "+Integer.toHexString(error)+" during "+phase);
    }
    /** Uploads the icon table (3 rows of RGBA32F: rect, effective average, opaque average) when it changed. */
    private void updateIconTable() {
        int v = LodColors.version;
        if (v == iconTexVersion)
            return;
        float[][] d = LodColors.iconData();
        if (d == null)
            return;
        int n = d[0].length / 4;
        FloatBuffer fb = BufferUtils.createFloatBuffer(n * 4 * 3);
        fb.put(d[0]).put(d[1]).put(d[2]);
        fb.flip();
        glActiveTexture(GL_TEXTURE0 + 6);
        glBindTexture(GL_TEXTURE_2D, iconTex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, n, 3, 0, GL_RGBA, GL_FLOAT, fb);
        glBindTexture(GL_TEXTURE_2D, 0);
        glActiveTexture(GL_TEXTURE0);
        iconTexVersion = v;
    }

    /** Builds the LOD projection: same FOV/aspect as the game's, but with its own near/far planes. */
    public FloatBuffer lodProjection(FloatBuffer gameProj, float near, float far) {
        projBuf.clear();
        for (int i = 0; i < 16; i++)
            projBuf.put(i, gameProj.get(i));
        projBuf.put(10, -(far + near) / (far - near));
        projBuf.put(14, -2f * far * near / (far - near));
        projBuf.position(0);
        projBuf.limit(16);
        return projBuf;
    }

    private void copyTerrainDepth(){
        net.minecraft.src.Minecraft mc=net.minecraft.src.Minecraft.getMinecraft();
        int w=mc.displayWidth,h=mc.displayHeight;
        if(depthTex==0)depthTex=glGenTextures();
        glBindTexture(GL_TEXTURE_2D,depthTex);
        if(w!=depthWidth || h!=depthHeight) {
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D,0,GL_DEPTH_COMPONENT24,w,h,0,GL_DEPTH_COMPONENT,GL_UNSIGNED_INT,(ByteBuffer)null);
            depthWidth=w;depthHeight=h;
        }
        glCopyTexSubImage2D(GL_TEXTURE_2D,0,0,0,0,0,w,h);
    }

    /** Preserve precise LOD self-occlusion, then translate its depth once for native terrain.
     * A GPU depth copy and one screen quad avoid drawing every terrain vertex twice. */
    private void resolveDepth(FloatBuffer modelView,FloatBuffer proj,FloatBuffer nativeProj,
                              float offX,float offY,float offZ,int anchorX,int anchorZ,int camX,int camZ,float realFar) {
        glActiveTexture(GL_TEXTURE0+4);
        int previous=glGetInteger(GL_TEXTURE_BINDING_2D);
        copyTerrainDepth();
        int w=depthWidth,h=depthHeight;
        inverseView.load(modelView);modelView.position(0);inverseView.invert();
        depthInverseProjection.load(proj);proj.position(0);depthInverseProjection.invert();
        org.lwjgl.util.vector.Matrix4f.mul(inverseView,depthInverseProjection,depthInverseViewProjection);
        inverseProjectionData.clear();depthInverseViewProjection.store(inverseProjectionData);inverseProjectionData.flip();
        glUseProgram(depthProgram);
        glUniform1i(uDepthTexture,4);glUniform1i(uDepthMask,7);glUniform2f(uDepthSize,w,h);
        glUniformMatrix4(uDepthInverse,false,inverseProjectionData);glUniform3f(uDepthOffset,offX,offY,offZ);
        glUniform2i(uDepthAnchor,anchorX,anchorZ);glUniform2i(uDepthCamera,camX,camZ);glUniform1f(uDepthFar,realFar);
        double ratio=(double)nativeProj.get(14)/proj.get(14);
        glUniform2f(uDepthTransform,(float)(0.5*(1-nativeProj.get(10)+ratio*(proj.get(10)-1))), (float)ratio);
        glUniform2f(uDepthView,(proj.get(10)-1)/proj.get(14),2/proj.get(14));
        glPushAttrib(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
        glColorMask(false,false,false,false);glDepthMask(true);glDepthFunc(GL_ALWAYS);glDisable(GL_CULL_FACE);
        glBindVertexArray(vao);glDrawArrays(GL_TRIANGLE_STRIP,0,4);glBindVertexArray(0);
        glPopAttrib();glEnable(GL_CULL_FACE);
        glBindTexture(GL_TEXTURE_2D,previous);glActiveTexture(GL_TEXTURE0);
    }

    private void setParentMask(LodTile tile){
        int size=LodMath.tileSizeBlocks(tile.level);
        glUniform1i(uFallbackMask,tile.drawCoverageMask);
        glUniform3f(uFallbackRect,(float)(tile.tx*(double)size-tile.gpuAnchorX),(float)(tile.tz*(double)size-tile.gpuAnchorZ),size*.25f);
    }

    private void drawPartialParent(LodTile tile,double eyeX,float eyeY,double eyeZ,boolean reflected){
        setParentMask(tile);
        int mask=reflected?127:faceMask(tile,(float)(eyeX-tile.gpuAnchorX),eyeY,(float)(eyeZ-tile.gpuAnchorZ));
        int at=tile.gpuFirstVertex,parts=tile.gpuFaceCounts==null?1:7;
        for(int part=0;part<parts;++part){
            int count=tile.gpuFaceCounts==null?tile.gpuVertexCount:tile.gpuFaceCounts[part];
            int skip = part == 0 ? tile.gpuWaterVertices : 0;
            at += skip;
            count -= skip;
            if(count>0&&(tile.gpuFaceCounts==null||(mask&(1<<part))!=0)){
                if(indexed){for(int offset=0;offset<count;offset+=65536){int take=Math.min(65536,count-offset);
                    org.lwjgl.opengl.GL32.glDrawElementsBaseVertex(GL_TRIANGLES,take/4*6,GL_UNSIGNED_SHORT,0L,at+offset);++submittedDraws;}}
                else {glDrawArrays(GL_TRIANGLES,at,count);++submittedDraws;}
                submittedVertices+=count;
            }
            at+=count;
        }
        ++partialParentDraws;glUniform1i(uFallbackMask,FULL_DRAW_MASK);
    }

    private void drawWaterSurfaces(float offX,float offY,float offZ,int anchorX,int anchorZ){
        boolean started=false;
        int previousDepth=0;
        for(OriginGroup origin:originPool){
            if(origin.waterMembers==0)continue;
            if(!started){
                glActiveTexture(GL_TEXTURE0+3);
                previousDepth=glGetInteger(GL_TEXTURE_BINDING_2D);
                copyTerrainDepth();
                glPushAttrib(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
                glEnable(GL_BLEND);
                glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
                glDepthFunc(GL_LESS);
                glUniform1i(uWaterSurfacePass,1);
                if(packedMaterials)glActiveTexture(GL_TEXTURE0+MATERIAL_TEXTURE_UNIT);
                started=true;
            }
            Page page=origin.owner;
            glBindVertexArray(page.vao);
            if(packedMaterials)glBindTexture(GL_TEXTURE_BUFFER,page.materialTexture);
            glUniform3f(uRenderOffset,offX+(origin.x-anchorX*16),offY,offZ+(origin.z-anchorZ*16));
            glUniform2i(uAnchorChunk,origin.x>>4,origin.z>>4);
            firsts.clear();
            counts.clear();
            // The indexed layout stores four consecutive corners per quad.
            int primitive=indexed?GL_QUADS:GL_TRIANGLES;
            for(LodTile tile:origin.waterTiles){
                if(tile.drawCoverageMask==FULL_DRAW_MASK){
                    firsts.put(tile.gpuFirstVertex);
                    counts.put(tile.gpuWaterVertices);
                }else{
                    setParentMask(tile);
                    glDrawArrays(primitive,tile.gpuFirstVertex,tile.gpuWaterVertices);
                    glUniform1i(uFallbackMask,FULL_DRAW_MASK);
                }
                submittedVertices+=tile.gpuWaterVertices;
                ++submittedDraws;
            }
            firsts.flip();
            counts.flip();
            if(firsts.hasRemaining())glMultiDrawArrays(primitive,firsts,counts);
        }
        if(started){
            glUniform1i(uWaterSurfacePass,0);
            glPopAttrib();
            glActiveTexture(GL_TEXTURE0+3);
            glBindTexture(GL_TEXTURE_2D,previousDepth);
            glActiveTexture(packedMaterials?GL_TEXTURE0+MATERIAL_TEXTURE_UNIT:GL_TEXTURE0);
        }
    }

    public void draw(List<LodTile> tiles, FloatBuffer modelView, FloatBuffer proj, FloatBuffer gameProjection, float offX, float offY, float offZ,
                     float[] fogColor, float fogStart, float fogEnd, int fogMode, float fogDensity, boolean fogEnabled,
                     int skyLightRgb, int anchorChunkX, int anchorChunkZ, int camChunkX, int camChunkZ, float realFar,
                     boolean flatTerrain, float waterYOffset,long visibilityRevision) {
        prepareGroups(tiles,visibilityRevision);
        if(groupedTileCount==0){submittedVertices=submittedDraws=0;return;}
        OriginGroup firstGroup=originPool.get(0);
        int geometryAnchorX=firstGroup.x,geometryAnchorZ=firstGroup.z;
        float geometryOffX=offX+(geometryAnchorX-anchorChunkX*16),geometryOffZ=offZ+(geometryAnchorZ-anchorChunkZ*16);
        if(firsts.capacity()<groupedTileCount){
            firsts=BufferUtils.createIntBuffer(Integer.highestOneBit(groupedTileCount)<<1);
            counts=BufferUtils.createIntBuffer(firsts.capacity());
        }
        inverseView.load(modelView);modelView.position(0);inverseView.invert();
        double eyeX=(double)inverseView.m30-offX+(double)anchorChunkX*16,eyeZ=(double)inverseView.m32-offZ+(double)anchorChunkZ*16;
        float eyeY=inverseView.m31-offY;boolean reflected=inverseView.determinant()<0;
        if(indexed){
            prepareDraws(eyeX,eyeY,eyeZ,reflected,visibilityRevision);
            submittedVertices=cachedVertices;submittedDraws=indirectDrawCount;
        }else submittedVertices=submittedDraws=0;

        boolean cull = glIsEnabled(GL_CULL_FACE);
        boolean blend = glIsEnabled(GL_BLEND);
        boolean alphaTest = glIsEnabled(GL_ALPHA_TEST);
        boolean depthTest = glIsEnabled(GL_DEPTH_TEST);
        int prevProgram = glGetInteger(GL_CURRENT_PROGRAM);

        if(!optimize){
            if(backdrop.begin(makamys.neodymium.lod.LodSettings.radius()))backdrop.end();
            glClear(GL_DEPTH_BUFFER_BIT);
        }
        glEnable(GL_CULL_FACE);
        glDisable(GL_BLEND);
        glDisable(GL_ALPHA_TEST);
        glEnable(GL_DEPTH_TEST);
        glDepthMask(true);

        glUseProgram(program);
        if(packedMaterials)glUniform1i(uQuadMaterials,MATERIAL_TEXTURE_UNIT);
        glUniformMatrix4(uModelView, false, modelView);
        glUniformMatrix4(uProj, false, proj);
        glUniform3f(uRenderOffset, geometryOffX, offY, geometryOffZ);
        glUniform4f(uFogColor, fogColor[0], fogColor[1], fogColor[2], 1f);
        glUniform2f(uFogStartEnd, fogStart, fogEnd);
        glUniform1i(uFogMode, fogMode);
        glUniform1i(uRadialFog,org.lwjgl.opengl.GLContext.getCapabilities().GL_NV_fog_distance && glGetInteger(34138)==34139?1:0);
        glUniform1f(uFogDensity, fogDensity);
        glUniform1i(uFogEnabled, fogEnabled ? 1 : 0);
        glUniform3f(uSkyLight, ((skyLightRgb >> 16) & 255) / 255f, ((skyLightRgb >> 8) & 255) / 255f, (skyLightRgb & 255) / 255f);
        glUniform1i(uOpaqueDepth,3);
        glUniform1i(uWaterSurfacePass,0);
        glUniform1i(uMask, 7);
        glUniform2i(uAnchorChunk, geometryAnchorX>>4, geometryAnchorZ>>4);
        glUniform2i(uCamChunk, camChunkX, camChunkZ);
        glUniform1f(uRealFar, realFar);
        glUniform1i(uFlatTerrain, flatTerrain ? 1 : 0);
        if(flatTerrain)glUniform1f(uFlatTextureEnd, Math.max(400,320+makamys.neodymium.config.Config.lodQuality));
        glUniform1f(uWaterYOffset, waterYOffset);
        if(optimize){
            if(fogEnabled){
                // The same horizon blend, using the already-bound LOD program and
                // supplied view matrix instead of a second program and GL queries.
                if(!indexed){inverseView.load(modelView);modelView.position(0);inverseView.invert();}
                inverseProjection.load(gameProjection);gameProjection.position(0);inverseProjection.invert();
                inverseProjectionData.clear();inverseProjection.store(inverseProjectionData);inverseProjectionData.flip();
                glUniformMatrix4(uInverseProjection,false,inverseProjectionData);
                rotation.clear();
                rotation.put(inverseView.m00).put(inverseView.m01).put(inverseView.m02);
                rotation.put(inverseView.m10).put(inverseView.m11).put(inverseView.m12);
                rotation.put(inverseView.m20).put(inverseView.m21).put(inverseView.m22).flip();
                glUniformMatrix3(uEyeToWorld,false,rotation);glUniform1i(uBackground,1);
                glPushAttrib(GL_DEPTH_BUFFER_BIT|GL_COLOR_BUFFER_BIT);
                glDisable(GL_CULL_FACE);glEnable(GL_BLEND);glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
                glDepthFunc(GL_LEQUAL);glDepthMask(false);
                glBindVertexArray(vao);glDrawArrays(GL_TRIANGLE_STRIP,0,4);glBindVertexArray(0);
                glPopAttrib();glEnable(GL_CULL_FACE);
            }
            glClear(GL_DEPTH_BUFFER_BIT);
        }
        glUniform1i(uBackground,0);

        glActiveTexture(GL_TEXTURE0 + 7);
        glBindTexture(GL_TEXTURE_2D, maskTex);
        if (maskDirty) {
            maskBuf.clear();
            maskBuf.put(mask);
            maskBuf.flip();
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, MASK_SIZE, MASK_SIZE, GL_RED, GL_UNSIGNED_BYTE, maskBuf);
            glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
            maskDirty = false;
        }

        updateIconTable();
        glUniform1i(uAtlas, 0);
        glUniform1i(uIcons, 6);
        glUniform1i(uLightmap,5);
        glActiveTexture(GL_TEXTURE0+5);
        int previousLightmap=glGetInteger(GL_TEXTURE_BINDING_2D);
        glBindTexture(GL_TEXTURE_2D,((LodHooks.Lightmap) net.minecraft.src.Minecraft.getMinecraft().entityRenderer).claritas$lightmapTexture());
        glActiveTexture(GL_TEXTURE0 + 6);
        glBindTexture(GL_TEXTURE_2D, iconTex);
        glActiveTexture(GL_TEXTURE0);
        int prevAtlas = glGetInteger(GL_TEXTURE_BINDING_2D);
        glBindTexture(GL_TEXTURE_2D, LodColors.atlasTexture());

        glUniform1i(uFallbackMask,FULL_DRAW_MASK);
        if(indexed)glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,indirect);
        int previousMaterials=0;
        Page boundMaterialPage=null;
        if(packedMaterials){
            glActiveTexture(GL_TEXTURE0+MATERIAL_TEXTURE_UNIT);
            previousMaterials=glGetInteger(GL_TEXTURE_BINDING_BUFFER);
        }
        for(int groupIndex=0;groupIndex<originCount;++groupIndex){
            OriginGroup origin=originPool.get(groupIndex);Page page=pages.get(origin.page);
            if(packedMaterials&&page!=boundMaterialPage){
                glBindTexture(GL_TEXTURE_BUFFER,page.materialTexture);
                boundMaterialPage=page;
            }
            glBindVertexArray(page.vao);
            int ax=origin.x,az=origin.z;
            glUniform3f(uRenderOffset,offX+(ax-anchorChunkX*16),offY,offZ+(az-anchorChunkZ*16));
            glUniform2i(uAnchorChunk,ax>>4,az>>4);
            if(indexed){
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,quadEbo);
                if(origin.words>0)org.lwjgl.opengl.ARBMultiDrawIndirect.glMultiDrawElementsIndirect(GL_TRIANGLES,GL_UNSIGNED_SHORT,
                        (long)origin.commandFirst*20,origin.words/5,0);
            }else{
                firsts.clear();counts.clear();
                for(LodTile tile:origin.tiles)if(tile.drawCoverageMask==FULL_DRAW_MASK){firsts.put(tile.gpuFirstVertex+tile.gpuWaterVertices);counts.put(tile.gpuVertexCount-tile.gpuWaterVertices);submittedVertices+=tile.gpuVertexCount-tile.gpuWaterVertices;}
                firsts.flip();counts.flip();glMultiDrawArrays(GL_TRIANGLES,firsts,counts);submittedDraws+=firsts.remaining();
            }
            for(LodTile tile:origin.partialTiles)
                drawPartialParent(tile,eyeX,eyeY,eyeZ,reflected);
        }
        drawWaterSurfaces(offX,offY,offZ,anchorChunkX,anchorChunkZ);
        if(packedMaterials){
            glBindTexture(GL_TEXTURE_BUFFER,previousMaterials);
            glActiveTexture(GL_TEXTURE0);
        }
        if(indexed)glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,0);
        glBindVertexArray(0);
        checkGl("terrain draw");
        resolveDepth(modelView,proj,gameProjection,offX,offY,offZ,anchorChunkX,anchorChunkZ,camChunkX,camChunkZ,realFar);
        checkGl("depth resolve");
        glActiveTexture(GL_TEXTURE0+5);
        glBindTexture(GL_TEXTURE_2D,previousLightmap);
        glActiveTexture(GL_TEXTURE0 + 7);
        glBindTexture(GL_TEXTURE_2D, 0);
        glActiveTexture(GL_TEXTURE0 + 6);
        glBindTexture(GL_TEXTURE_2D, 0);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, prevAtlas);
        glUseProgram(prevProgram);

        if (!cull) glDisable(GL_CULL_FACE);
        if (blend) glEnable(GL_BLEND);
        if (alphaTest) glEnable(GL_ALPHA_TEST);
        if (!depthTest) glDisable(GL_DEPTH_TEST);
    }
}

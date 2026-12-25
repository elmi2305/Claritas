/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import makamys.neodymium.util.Util;
import makamys.neodymium.benchmark.RendererGpuProfiler;
import makamys.neodymium.renderer.GpuMemoryLedger;
import makamys.neodymium.renderer.GpuBufferBudget;
import makamys.neodymium.renderer.WorldCurvature;
import org.lwjgl.BufferUtils;
import org.lwjgl.util.vector.Matrix4f;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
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
import static org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE;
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
    private static final boolean BATCH_THIN_DRAWS=Boolean.getBoolean("neodymium.lod.benchmarkBatchThinDraws");
    static final boolean SCREEN_COMPOSITE=Boolean.parseBoolean(System.getProperty("neodymium.lod.screenComposite","true"));
    private static final int SCREEN_COMPOSITE_MIN_TILES=1024;
    static final boolean INTERSECT_FACE_REGIONS=Boolean.parseBoolean(System.getProperty("neodymium.lod.intersectFaceRegions","true"));
    private org.lwjgl.opengl.ARBDebugOutputCallback debugCallback;
    private final makamys.neodymium.lod.TerrainLodShader backdrop=new makamys.neodymium.lod.TerrainLodShader();
    private int uRadialFog,uBackground,uEyeToWorld,uInverseProjection;
    private final org.lwjgl.util.vector.Matrix4f inverseView=new org.lwjgl.util.vector.Matrix4f();
    private final org.lwjgl.util.vector.Matrix4f inverseProjection=new org.lwjgl.util.vector.Matrix4f();
    private final FloatBuffer rotation=BufferUtils.createFloatBuffer(9);
    private final FloatBuffer inverseProjectionData=BufferUtils.createFloatBuffer(16);
    private int depthProgram,depthTex,depthWidth,depthHeight;
    private int uDepthTexture,uDepthMask,uDepthSize,uDepthInverse,uDepthOffset,uDepthAnchor,uDepthCamera,uDepthTransform,uDepthView,uDepthFar;
    private int compositeProgram,compositeColorTex,compositeDepthTex,compositeWidth,compositeHeight;
    private int uCompositeColor,uCompositeDepth;
    private int uCompositeReproject, uCompositeToSource, uCompositeToTarget;
    private final Matrix4f compositeView = new Matrix4f(), compositeProjection = new Matrix4f();
    private final Matrix4f compositeTarget = new Matrix4f(), compositeSource = new Matrix4f();
    private final Matrix4f compositeTargetInverse = new Matrix4f(), compositeSourceInverse = new Matrix4f();
    private final Matrix4f compositeToSource = new Matrix4f(), compositeToTarget = new Matrix4f();
    private final FloatBuffer compositeMatrix = BufferUtils.createFloatBuffer(16);
    private boolean compositeSourceGlobe;
    private static final int COMPOSITE_KEY_SIZE=87;
    private final int[] compositeKey=new int[COMPOSITE_KEY_SIZE],cachedCompositeKey=new int[COMPOSITE_KEY_SIZE],candidateCompositeKey=new int[COMPOSITE_KEY_SIZE];
    private final IntBuffer compositeViewport=BufferUtils.createIntBuffer(16);
    private boolean compositeValid,candidateCompositeValid;
    private int candidateCompositeFrames,maskTextureRevision;
    public long screenCompositeHits,screenCompositeMisses,screenCompositeCaptures;
    public long screenCompositeReprojections;
    public long screenCompositeGlobeCaptures;
    private final org.lwjgl.util.vector.Matrix4f depthInverseProjection=new org.lwjgl.util.vector.Matrix4f();
    private final org.lwjgl.util.vector.Matrix4f depthInverseViewProjection=new org.lwjgl.util.vector.Matrix4f();
    public long depthBytes(){return (long)depthWidth*depthHeight*4;}
    public long compositeBytes(){return (long)compositeWidth*compositeHeight*8;}
    public static final int MASK_SIZE = 256;
    private static final int PAGE_VERTICES = 1 << 19; // ~9 MiB packed: finer VRAM granularity and faster page retirement.
    private static final int MAX_MESH_VERTICES = Integer.MAX_VALUE / LodMesher.VERTEX_BYTES;
    private static final int MATERIAL_TEXTURE_UNIT = 4;
    static final class Page {
        final int index;
        final LodPageRanges ranges;
        final LodLongMap<OriginGroup> origins=new LodLongMap<>();
        OriginGroup recentOrigin;
        int vbo,vao,materialTexture;
        long trackedBytes;
        Page(int index,int capacity,int vbo,int vao){this.index=index;ranges=new LodPageRanges(capacity);this.vbo=vbo;this.vao=vao;trackedBytes=vbo==0?0:(long)capacity*LodMesher.VERTEX_BYTES;}
    }
    private static final class Allocation {
        final Page page;final int first;final boolean priorErrorsChecked;
        Allocation(Page page,int first,boolean priorErrorsChecked){
            this.page=page;this.first=first;this.priorErrorsChecked=priorErrorsChecked;
        }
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
    public long originGroupBuilds,originGroupReuses,originMapLookups;
    private long trackedVertexBytes;
    private boolean cachedReflected;
    public long commandRegionReuses,commandRegionScans,commandRegionIntersections;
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
        int words, vertices, quads, commandFirst, streamIndex, batchedFirst, batchedCount;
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
            if(!tile.fullDraw())commandsDirty |= setMember(partialTiles,partialMembers++,tile);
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
    private int submittedIndirectDraws;
    private IntBuffer batchedCommands;
    private ShortBuffer batchedIndices;
    private IntBuffer drawCommands;
    private long lastMutation,lastMaintenance;
    public long commandBuilds,commandReuses,compactions,deferredUploads;
    public long reclaimedMeshes,reclaimedMeshBytes;
    public boolean indexed(){return indexed;}
    private boolean packedMaterials;
    private boolean deferredQuadMaterials;
    private int materialAlignment,uQuadMaterials;
    boolean packedMaterials(){return packedMaterials;}
    boolean deferredQuadMaterials(){return deferredQuadMaterials;}
    int vertexBytes(){return packedMaterials?LodMesher.PACKED_VERTEX_BYTES+LodMesher.QUAD_MATERIAL_BYTES/4:LodMesher.VERTEX_BYTES;}
    public int triangleCount(int vertices){return indexed?vertices/2:vertices/3;}
    public long indexBytes(){return BATCH_THIN_DRAWS&&quadCapacity>0
            ? (LodThinDrawBatch.BASE_INDEX_COUNT+LodThinDrawBatch.EXTRA_INDEX_COUNT)*2L : (long)quadCapacity*6*2;}
    int rawCommandCount(){return indirectDrawCount;}
    int submittedIndirectCount(){return submittedIndirectDraws;}
    int batchIndexBytes(){return batchedIndices==null?0:batchedIndices.remaining()*Short.BYTES;}
    public long commandBytes(){return (long)indirectWords*4;}
    public long commandCacheBytes(){
        long words=0;
        for(OriginGroup group:originPool)words+=group.commands.length+group.faceMasks.length;
        return words*Integer.BYTES;
    }
    private int program;
    private int uFallbackMask,uFallbackRect,uWaterSurfacePass,uOpaqueDepth,uClipWorld,uLinearFogStrength;
    private int uSurfaceHoles;
    private final IntBuffer surfaceHoles=BufferUtils.createIntBuffer(LodSurfaceCut.WORDS);
    public long partialParentDraws;
    private int uRimLevelPlusOne,uRim,uDetailColors;
    private final IntBuffer rimData=BufferUtils.createIntBuffer(64*4);
    public long cutRimQuads,cutBackingBytes;
    private int uModelView, uProj, uRenderOffset, uFogColor, uFogStartEnd, uFogMode, uFogDensity, uSkyLight,
            uMask, uAnchorChunk, uCamChunk, uFogEnabled, uAtlas, uIcons, uRealFar, uLightmap,
            uFlatTerrain, uFlatTextureEnd, uWaterYOffset, uCurvatureRadius;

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
        deferredQuadMaterials=packedMaterials&&LodMesher.DEFER_QUAD_MATERIALS;
        program = compile("lod",packedMaterials,deferredQuadMaterials);
        if(program==0&&deferredQuadMaterials){
            deferredQuadMaterials=false;
            program=compile("lod",true,false);
        }
        if(program==0&&packedMaterials){packedMaterials=false;program=compile("lod",false,false);}
        if (program == 0)
            return false;
        depthProgram=compile("lod-depth");
        if(depthProgram==0){glDeleteProgram(program);program=0;return false;}
        if(SCREEN_COMPOSITE){
            compositeProgram=compile("lod-composite");
            if(compositeProgram!=0){
                uCompositeColor=glGetUniformLocation(compositeProgram,"sceneColor");
                uCompositeDepth=glGetUniformLocation(compositeProgram,"sceneDepth");
                uCompositeReproject=glGetUniformLocation(compositeProgram,"reproject");
                uCompositeToSource=glGetUniformLocation(compositeProgram,"targetToSource");
                uCompositeToTarget=glGetUniformLocation(compositeProgram,"sourceToTarget");
            }
        }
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
        uCurvatureRadius = glGetUniformLocation(program, "curvatureRadius");
        uRadialFog = glGetUniformLocation(program, "radialFog");
        uBackground=glGetUniformLocation(program,"background");
        uWaterSurfacePass=glGetUniformLocation(program,"waterSurfacePass");
        uOpaqueDepth=glGetUniformLocation(program,"opaqueDepth");
        uClipWorld=glGetUniformLocation(program,"clipWorld");
        uLinearFogStrength=glGetUniformLocation(program,"linearFogStrength");
        uFallbackMask=glGetUniformLocation(program,"fallbackMask");uFallbackRect=glGetUniformLocation(program,"fallbackRect");
        uSurfaceHoles=glGetUniformLocation(program,"surfaceHoles[0]");
        uRimLevelPlusOne=glGetUniformLocation(program,"rimLevelPlusOne");uRim=glGetUniformLocation(program,"rim[0]");
        uDetailColors=glGetUniformLocation(program,"detailColors");
        int previousProgram=glGetInteger(GL_CURRENT_PROGRAM);
        glUseProgram(program);
        glUniform1(glGetUniformLocation(program,"palette[0]"),
                BufferUtils.createIntBuffer(LodDetailLegend.COLORS.length).put(LodDetailLegend.COLORS).flip());
        glUseProgram(previousProgram);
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
        return compile(name,false,false);
    }

    private static int compile(String name,boolean packedMaterials,boolean deferredQuadMaterials) {
        String vertex=Util.readFile("shaders/"+name+".vert");
        String fragment=Util.readFile("shaders/"+name+".frag");
        if(packedMaterials)vertex=define(vertex,"PACKED_MATERIALS");
        if(deferredQuadMaterials){
            vertex=define(vertex,"DEFER_QUAD_MATERIALS");
            fragment=define(fragment,"DEFER_QUAD_MATERIALS");
        }
        int vs = shader(GL_VERTEX_SHADER, vertex);
        int fs = shader(GL_FRAGMENT_SHADER,fragment);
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

    private static String define(String shader,String name){
        int firstLine=shader.indexOf('\n')+1;
        return shader.substring(0,firstLine)+"#define "+name+"\n"+shader.substring(firstLine);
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
        if(compositeProgram!=0)glDeleteProgram(compositeProgram);
        if(compositeColorTex!=0)glDeleteTextures(compositeColorTex);
        if(compositeDepthTex!=0)glDeleteTextures(compositeDepthTex);
        compositeProgram=compositeColorTex=compositeDepthTex=compositeWidth=compositeHeight=0;
        compositeValid=false;candidateCompositeValid=false;candidateCompositeFrames=0;
        if(quadEbo!=0)glDeleteBuffers(quadEbo);if(indirect!=0)glDeleteBuffers(indirect);
        for(LodTile tile:resident){tile.gpuResidentIndex=-1;tile.cutFaces=null;}
        cutBackingBytes=0;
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
        long start=LodWorkTrace.begin();
        try{return uploadImpl(t,r);}finally{LodWorkTrace.end(LodWorkTrace.Op.UPLOAD,start);}
    }
    /** A failed GL upload must never become the tile's published address. */
    static final class UploadFault extends IllegalStateException {
        final boolean fatal,mayRecover;
        UploadFault(String message,boolean fatal,boolean mayRecover){
            super(message);this.fatal=fatal;this.mayRecover=mayRecover;
        }
    }
    private static void uploadErrors(String phase,boolean prior){
        int error=glGetError();
        if(error==GL_NO_ERROR)return;
        StringBuilder message=new StringBuilder("LOD ").append(phase).append(" GL error(s):");
        boolean fatal=false,mayRecover=true;int count=0;
        while(error!=GL_NO_ERROR){
            message.append(" 0x").append(Integer.toHexString(error));
            // GL_OUT_OF_MEMORY and GL_CONTEXT_LOST cannot promise valid GL contents.
            fatal |= error==GL_OUT_OF_MEMORY||error==0x0507;
            // A mapped/replaced backing can become usable without a terrain edit.
            mayRecover &= error==GL_INVALID_OPERATION||error==GL_INVALID_VALUE;
            if(++count==16){fatal=true;message.append(" (additional flags not consumed)");break;}
            error=glGetError();
        }
        if(prior&&!fatal){System.err.println("[Renderer GPU] "+message+" (predates this upload)");return;}
        throw new UploadFault(message.toString(),fatal,!prior&&!fatal&&mayRecover);
    }
    private static void uploadBounds(boolean ok,String phase){
        if(!ok)throw new UploadFault("Invalid LOD upload "+phase,false,false);
    }
    private boolean uploadImpl(LodTile t, LodMesher.Result r) {
        int n=r.vertexCount,stride=positionStride();
        uploadBounds(n>=0&&n<=MAX_MESH_VERTICES&&r.data!=null&&r.dataLength>=0&&r.dataLength<=r.data.length,"source range");
        if(n==0){
            uploadBounds(r.dataLength==0,"empty payload");
            removeResident(t);
            t.gpuFirstVertex=Integer.MAX_VALUE;
            publishLayout(t,r);
            return true;
        }
        uploadBounds(r.packedMaterials==packedMaterials&&(!packedMaterials||((n&3)==0&&materialAlignment>0))
                &&(long)n*stride+(packedMaterials?materialBytes(n):0)==r.dataLength,"source layout");
        Allocation allocation=allocate(n);
        if(allocation==null){++deferredUploads;return false;}
        try{
            Page page=allocation.page;int first=allocation.first,capacity=page.ranges.capacity;
            long pos=(long)first*stride,posBytes=(long)n*stride;
            long materialBase=packedMaterials?materialOffset(capacity):page.trackedBytes;
            long mat=packedMaterials?materialBase+materialBytes(first):0;
            uploadBounds(first>=0&&(long)first+n<=capacity&&(!packedMaterials||(first&3)==0)&&page.vbo!=0
                    &&pos+posBytes<=materialBase&&materialBase<=page.trackedBytes
                    &&(!packedMaterials||mat+materialBytes(n)<=page.trackedBytes),"page range");
            if(!allocation.priorErrorsChecked)uploadErrors("before upload",true);
            if(staging.capacity()<r.dataLength)staging=BufferUtils.createByteBuffer(r.dataLength>=(1<<30)?r.dataLength:Integer.highestOneBit(r.dataLength)<<1);
            staging.clear();staging.put(r.data,0,r.dataLength);staging.flip();
            try{
                glBindBuffer(GL_ARRAY_BUFFER,page.vbo);
                // Do not write through an unrelated old binding if binding failed.
                uploadErrors("allocation/bind",false);
                staging.limit((int)posBytes);
                glBufferSubData(GL_ARRAY_BUFFER,pos,staging);
                if(packedMaterials){
                    uploadErrors("positions",false);
                    staging.limit(r.dataLength).position((int)posBytes);
                    glBufferSubData(GL_ARRAY_BUFFER,mat,staging);
                }
            }catch(RuntimeException error){
                try{glBindBuffer(GL_ARRAY_BUFFER,0);}catch(RuntimeException cleanup){error.addSuppressed(cleanup);}
                throw error;
            }
            glBindBuffer(GL_ARRAY_BUFFER,0);
            uploadErrors(packedMaterials?"material/restore":"positions/restore",false);
        }catch(RuntimeException error){
            try{freeRange(allocation.page,allocation.first,n);}catch(RuntimeException cleanup){error.addSuppressed(cleanup);}
            throw error;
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
        // The same successful upload owns all geometry and the derived
        // cut side data; deferral or rejection must change neither.
        t.cutFaces=r.cutFaces;
        if(t.cutFaces!=null)cutBackingBytes+=t.cutFaces.bytes();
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
        if(t.cutFaces!=null){cutBackingBytes-=t.cutFaces.bytes();t.cutFaces=null;}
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
        for(Page page:pages)if(page!=null){int first=page.ranges.allocate(count);if(first>=0){used+=count;return new Allocation(page,first,false);}}
        Page added=createPage(Math.max(PAGE_VERTICES,count));
        if(added!=null){int first=added.ranges.allocate(count);used+=count;return new Allocation(added,first,true);}
        // At budget pressure, repack one bounded page, never the entire arena.
        Page candidate=null;
        if(optimize)for(Page page:pages)if(page!=null&&page.ranges.capacity-page.ranges.used()>=count
                &&(candidate==null||page.ranges.used()<candidate.ranges.used()))candidate=page;
        if(candidate!=null&&compact(candidate)){
            int first=candidate.ranges.allocate(count);if(first>=0){used+=count;return new Allocation(candidate,first,true);}
        }
        return null;
    }
    private boolean pageFitsBudget(int vertices){
        long headroom=pageCount()==0?0:Math.min(pageBytes(PAGE_VERTICES),GpuMemoryLedger.budgetBytes()/16);
        return pageBytes(vertices)+headroom<=GpuMemoryLedger.availableBytes();
    }
    private Page createPage(int vertices){
        if(!pageFitsBudget(vertices)){++pageHeadroomDeferrals;return null;}
        uploadErrors("before upload",true);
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
        if(bytes>GpuMemoryLedger.availableBytes())return false;
        uploadErrors("before upload",true);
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
        quadCapacity=BATCH_THIN_DRAWS?LodThinDrawBatch.BASE_INDEX_COUNT/6
                :Math.max(256,Integer.highestOneBit(Math.max(1,quads-1))<<1);
        java.nio.ShortBuffer ids=BufferUtils.createShortBuffer(quadCapacity*6);
        for(int q=0;q<quadCapacity;q++){int b=q*4;ids.put((short)b).put((short)(b+1)).put((short)(b+2)).put((short)b).put((short)(b+2)).put((short)(b+3));}ids.flip();
        if(quadEbo==0)quadEbo=glGenBuffers();
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,quadEbo);
        if(BATCH_THIN_DRAWS){
            glBufferData(GL_ELEMENT_ARRAY_BUFFER,indexBytes(),GL_DYNAMIC_DRAW);
            glBufferSubData(GL_ELEMENT_ARRAY_BUFFER,0,ids);
        }else glBufferData(GL_ELEMENT_ARRAY_BUFFER,ids,GL_STATIC_DRAW);
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,0);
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
        for(Page page:pages)if(page!=null){
            page.origins.clear();
            page.recentOrigin=null;
        }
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
                // Tile order interleaves pages. Each page usually still
                // draws from the same mesh origin as its previous tile.
                group=page.recentOrigin;
                if(group==null||!group.matches(tile)){
                    ++originMapLookups;
                    long key=LodMath.chunkKey(tile.gpuAnchorX,tile.gpuAnchorZ);
                    group=page.origins.get(key);
                    if(group==null){
                        group=new OriginGroup(page,tile.gpuAnchorX,tile.gpuAnchorZ,key);
                        page.origins.put(key,group);
                    }
                    page.recentOrigin=group;
                }
            }
            if(group.members==0)originPool.add(group);
            group.add(tile);
            drawState.assign(tile,group);
            ++groupedTileCount;
        }
        for(OriginGroup previous:previousOrigins)if(previous.members==0){
            Page owner=previous.owner;
            owner.origins.remove(previous.key);
            if(owner.recentOrigin==previous)owner.recentOrigin=null;
        }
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
        if(moving&&INTERSECT_FACE_REGIONS){
            for(OriginGroup group:originPool)drawRegion.intersect(group.faceRegion);
            commandRegionIntersections+=originCount;
        }else if(moving){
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
        IntBuffer commands=BATCH_THIN_DRAWS?packThinDraws():drawCommands;
        indirectWords=commands.remaining();
        submittedIndirectDraws=indirectWords/5;
        if(indirect==0)indirect=glGenBuffers();
        glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,indirect);
        glBufferData(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,commands,GL_STATIC_DRAW);
        glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,0);
        checkGl("draw commands");
        uploadedCommandStream=commandStream;
    }

    private IntBuffer packThinDraws(){
        if(batchedCommands==null||batchedCommands.capacity()<drawCommands.remaining())
            batchedCommands=BufferUtils.createIntBuffer(drawCommands.capacity());
        if(batchedIndices==null)batchedIndices=BufferUtils.createShortBuffer(LodThinDrawBatch.EXTRA_INDEX_COUNT);
        batchedCommands.clear();
        batchedIndices.clear();
        for(OriginGroup group:originPool){
            group.batchedFirst=batchedCommands.position()/5;
            LodThinDrawBatch.appendGroup(drawCommands,group.commandFirst*5,group.words,batchedCommands,batchedIndices);
            group.batchedCount=batchedCommands.position()/5-group.batchedFirst;
        }
        batchedCommands.flip();
        batchedIndices.flip();
        if(batchedIndices.hasRemaining()){
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,quadEbo);
            glBufferSubData(GL_ELEMENT_ARRAY_BUFFER,(long)LodThinDrawBatch.BASE_INDEX_COUNT*Short.BYTES,batchedIndices);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,0);
        }
        return batchedCommands;
    }

    /** Pack the current group order from CPU-cached ranges. A mesh mutation
     * invalidates its own group through LodGpuDrawState. */
    private boolean assembleDrawCommands(double x,float y,double z,boolean reflected,long visibilityRevision){
        if(uploadedCommandStream==commandStream&&cachedVisibilityRevision==visibilityRevision&&cachedGeometryRevision==drawState.geometryRevision
                &&cachedReflected==reflected&&(reflected||drawRegion.contains(x,y,z))){
            ++commandReuses;++commandRegionReuses;return false;
        }
        boolean requireIntervals=INTERSECT_FACE_REGIONS&&!reflected&&!drawRegion.samePose(x,y,z);
        boolean same=uploadedCommandStream==commandStream&&cachedGroups==originCount;
        for(int i=0;i<originCount;++i){
            OriginGroup group=originPool.get(i);
            group.reuseCommands=canReuseCommands(group,x,y,z,reflected,requireIntervals);
            same &= group.reuseCommands&&group.stream==commandStream&&group.streamIndex==i;
        }
        if(same){
            cacheDrawRegion(x,y,z,reflected,visibilityRevision);
            ++commandReuses;
            return false;
        }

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
                buildGroupCommands(group,x,y,z,reflected,requireIntervals);
                ++commandGroupBuilds;
            }
            cachedVertices+=group.vertices;
            group.stream=commandStream;group.streamIndex=i;
        }
        cacheDrawRegion(x,y,z,reflected,visibilityRevision);
        drawCommands.flip();indirectWords=drawCommands.remaining();
        return true;
    }

    private static boolean canReuseCommands(OriginGroup group,double x,float y,double z,boolean reflected,boolean requireInterval){
        if(group.commandsDirty||group.reflected!=reflected)return false;
        if(reflected)return true;
        if(group.faceRegion.contains(x,y,z)){
            if(requireInterval&&!group.faceRegion.hasInterval())cacheGroupPose(group,x,y,z,true);
            return true;
        }
        for(int i=0;i<group.tiles.size();++i){
            if(group.faceMasks[i]!=faceMask(group.tiles.get(i),(float)(x-group.x),y,(float)(z-group.z)))return false;
        }
        cacheGroupPose(group,x,y,z,requireInterval);
        return true;
    }

    private void buildGroupCommands(OriginGroup group,double x,float y,double z,boolean reflected,boolean requireInterval){
        int start=drawCommands.position(),previousMax=maxCommandQuads;
        float localX=(float)(x-group.x),localZ=(float)(z-group.z);
        boolean recordInterval=INTERSECT_FACE_REGIONS&&startGroupPose(group,x,y,z,reflected,requireInterval);
        group.faceMasks=resizeCache(group.faceMasks,group.tiles.size());
        group.vertices=0;maxCommandQuads=1;
        for(int i=0;i<group.tiles.size();++i){
            LodTile tile=group.tiles.get(i);
            if(recordInterval)group.faceRegion.include(tile.gpuBounds,group.x,group.z);
            int mask=reflected?127:faceMask(tile,localX,y,localZ);
            group.faceMasks[i]=mask;
            if(!tile.fullDraw()){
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
        if(!INTERSECT_FACE_REGIONS)cacheGroupPose(group,x,y,z,false);
    }

    private static int[] resizeCache(int[] cache,int length){
        if(length<=cache.length&&cache.length<=Math.max(64,length*4))return cache;
        return new int[Math.max(16,Integer.highestOneBit(Math.max(1,length-1))<<1)];
    }

    private static boolean startGroupPose(OriginGroup group,double x,float y,double z,boolean reflected,boolean requireInterval){
        boolean moving=!reflected&&(requireInterval||!group.faceRegion.samePose(x,y,z));
        group.faceRegion.reset(x,y,z,moving);
        return moving;
    }

    private static void cacheGroupPose(OriginGroup group,double x,float y,double z,boolean requireInterval){
        if(startGroupPose(group,x,y,z,group.reflected,requireInterval))
            for(LodTile tile:group.tiles)group.faceRegion.include(tile.gpuBounds,group.x,group.z);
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
                              float offX,float offY,float offZ,int anchorX,int anchorZ,int camX,int camZ,float realFar,List<LodTile> tiles) {
        glActiveTexture(GL_TEXTURE0+4);
        int previous=glGetInteger(GL_TEXTURE_BINDING_2D);
        copyTerrainDepth();
        int w=depthWidth,h=depthHeight;
        inverseView.load(modelView);modelView.position(0);inverseView.invert();
        depthInverseProjection.load(proj);proj.position(0);depthInverseProjection.invert();
        org.lwjgl.util.vector.Matrix4f.mul(inverseView,depthInverseProjection,depthInverseViewProjection);
        inverseProjectionData.clear();depthInverseViewProjection.store(inverseProjectionData);inverseProjectionData.flip();
        if(LodAimTrace.active!=null)LodAimTrace.active.depth(depthInverseViewProjection,offX,offY,offZ,anchorX,anchorZ,w,h,tiles);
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
        glUniform1i(uFallbackMask,tile.drawCoverageMask|(tile.surfaceCut==null?0:65536));
        if(tile.surfaceCut!=null){
            surfaceHoles.clear();surfaceHoles.put(tile.surfaceCut.holes);surfaceHoles.flip();
            glUniform4(uSurfaceHoles,surfaceHoles);
        }
        glUniform3f(uFallbackRect,(float)(tile.tx*(double)size-tile.gpuAnchorX),(float)(tile.tz*(double)size-tile.gpuAnchorZ),size*.25f);
    }

    private void drawPartialParent(LodTile tile,double eyeX,float eyeY,double eyeZ,boolean reflected,boolean deferRims){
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
        if(!deferRims)drawRims(tile,eyeX,eyeZ);
        ++partialParentDraws;glUniform1i(uFallbackMask,FULL_DRAW_MASK);
    }
    private void drawRims(LodTile tile,double eyeX,double eyeZ){
        boolean quarters=tile.drawCoverageMask!=FULL_DRAW_MASK
                &&makamys.neodymium.config.Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY
                &&LodZoom.magnification()>1&&LodSurfaceCut.outsideHandoff(tile,eyeX,eyeZ);
        if(!quarters&&tile.surfaceCut==null)return;
        LodSurfaceCut edges=LodSurfaceCut.backing(tile);
        if(edges!=null){
            int words=edges.rimWords(tile,quarters);
            if(words>0){
                // Attribute-free, with the same projection, depth, discard
                // mask and atlas as the parent. No GPU memory allocation.
                glBindVertexArray(vao);
                glUniform1i(uRimLevelPlusOne,tile.level+1);
                for(int i=0;i<words;){
                    int n=Math.min(words-i,rimData.capacity());
                    rimData.clear();rimData.put(edges.rimData(),i,n);rimData.flip();
                    glUniform4(uRim,rimData);
                    glDrawArrays(GL_TRIANGLES,0,n/4*6);
                    ++submittedDraws;submittedVertices+=n/4*6;cutRimQuads+=n/4;i+=n;
                }
                glUniform1i(uRimLevelPlusOne,0);
                glBindVertexArray(pages.get(tile.gpuPage).vao);
            }
        }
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
                if(tile.fullDraw()){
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

    private int screenCompositeAction(List<LodTile> tiles,FloatBuffer modelView,FloatBuffer proj,FloatBuffer gameProjection,
            float offX,float offY,float offZ,float[] fogColor,float fogStart,float fogEnd,int fogMode,float fogDensity,
            boolean fogEnabled,float linearFogStrength,int skyLightRgb,int anchorChunkX,int anchorChunkZ,int camChunkX,int camChunkZ,
            float realFar,boolean flatTerrain,float waterYOffset,long visibilityRevision,boolean stableGlobe){
        if(!SCREEN_COMPOSITE||compositeProgram==0||!LodSettings.fullWorld()||-offY<65536
                ||makamys.neodymium.renderer.TeleportTransition.active()
                ||(!stableGlobe&&(tiles.size()<SCREEN_COMPOSITE_MIN_TILES || WorldCurvature.radiusAtEye(-offY)>0))||maskDirty
                ||glGetInteger(GL_FRAMEBUFFER_BINDING)!=0){
            compositeValid=false;candidateCompositeValid=false;candidateCompositeFrames=0;return 0;
        }
        net.minecraft.src.Minecraft mc=net.minecraft.src.Minecraft.getMinecraft();
        int width=mc.displayWidth,height=mc.displayHeight;
        compositeViewport.clear();glGetInteger(GL_VIEWPORT,compositeViewport);
        int vx=compositeViewport.get(0),vy=compositeViewport.get(1),vw=compositeViewport.get(2),vh=compositeViewport.get(3);
        if(width<=0||height<=0||vx!=0||vy!=0||vw!=width||vh!=height){candidateCompositeValid=false;candidateCompositeFrames=0;return 0;}
        int n=0;
        for(int i=0;i<16;i++)compositeKey[n++]=Float.floatToIntBits(modelView.get(i));
        for(int i=0;i<16;i++)compositeKey[n++]=Float.floatToIntBits(proj.get(i));
        for(int i=0;i<16;i++)compositeKey[n++]=Float.floatToIntBits(gameProjection.get(i));
        compositeKey[n++]=Float.floatToIntBits(offX);compositeKey[n++]=Float.floatToIntBits(offY);compositeKey[n++]=Float.floatToIntBits(offZ);
        boolean terrainFogActive = fogEnabled && fogEnd > 0 && (fogMode != GL_LINEAR || linearFogStrength != 0);
        for(int i=0;i<4;i++)compositeKey[n++]=terrainFogActive?Float.floatToIntBits(fogColor[i]):0;
        compositeKey[n++]=Float.floatToIntBits(fogStart);compositeKey[n++]=Float.floatToIntBits(fogEnd);
        compositeKey[n++]=Float.floatToIntBits(fogDensity);compositeKey[n++]=Float.floatToIntBits(linearFogStrength);
        compositeKey[n++]=Float.floatToIntBits(realFar);compositeKey[n++]=Float.floatToIntBits(waterYOffset);
        float eyeRadius = WorldCurvature.radiusAtEye(-offY);
        compositeKey[n++]=Float.floatToIntBits(eyeRadius);
        compositeKey[n++]=skyLightRgb;compositeKey[n++]=fogMode;compositeKey[n++]=fogEnabled?1:0;compositeKey[n++]=flatTerrain?1:0;
        compositeKey[n++]=LodSettings.radius();compositeKey[n++]=LodColors.version;
        compositeKey[n++]=LodLoading.detailColors?1:0;
        int[] lightmap=mc.entityRenderer.lightmapColors;
        int skyLightHash = 0;
        // LOD vertices sample only the zero-block-light column. The other
        // columns can flicker even while all visible terrain stays unchanged.
        if (lightmap != null) {
            for (int i = 0; i < lightmap.length; i += 16) skyLightHash = skyLightHash * 31 + lightmap[i];
        }
        compositeKey[n++]=skyLightHash;compositeKey[n++]=maskTextureRevision;
        compositeKey[n++]=vx;compositeKey[n++]=vy;compositeKey[n++]=vw;compositeKey[n++]=vh;
        compositeKey[n++]=width;compositeKey[n++]=height;
        n=putLong(compositeKey,n,mc.theWorld==null?0:mc.theWorld.getWorldTime());
        n=putLong(compositeKey,n,geometryRevision);n=putLong(compositeKey,n,visibilityRevision);
        compositeKey[n++]=anchorChunkX;compositeKey[n++]=anchorChunkZ;compositeKey[n++]=camChunkX;compositeKey[n++]=camChunkZ;
        if(n!=COMPOSITE_KEY_SIZE)throw new IllegalStateException("LOD composite key size mismatch: "+n);
        if(compositeValid&&sameCompositeKey(cachedCompositeKey,compositeKey)){
            ++screenCompositeHits;return 1;
        }
        if (stableGlobe) {
            compositeView.load(modelView.duplicate());
            compositeProjection.load(gameProjection.duplicate());
            Matrix4f.mul(compositeProjection, compositeView, compositeTarget);
            if (compositeValid && compositeSourceGlobe && sameGlobeState()) {
                boolean sameView = java.util.Arrays.equals(cachedCompositeKey, 0, 12, compositeKey, 0, 12);
                if (sameView) {
                    ++screenCompositeHits;
                    return 1;
                }
                if (Matrix4f.invert(compositeTarget, compositeTargetInverse) != null) {
                    Matrix4f.mul(compositeSource, compositeTargetInverse, compositeToSource);
                    Matrix4f.mul(compositeTarget, compositeSourceInverse, compositeToTarget);
                    ++screenCompositeHits;
                    ++screenCompositeReprojections;
                    return 4;
                }
            }
        }
        compositeValid=false;++screenCompositeMisses;
        if(candidateCompositeValid&&sameCompositeKey(candidateCompositeKey,compositeKey))++candidateCompositeFrames;
        else {System.arraycopy(compositeKey,0,candidateCompositeKey,0,COMPOSITE_KEY_SIZE);candidateCompositeValid=true;candidateCompositeFrames=1;}
        if (candidateCompositeFrames < 2) return 0;
        float surface = WorldCurvature.surfaceRadius(eyeRadius, -offY);
        return stableGlobe && globeInsideFrame(compositeTarget, eyeRadius, surface + LodView.TERRAIN_TOP + 512)
                ? 3 : 2;
    }

    private boolean sameGlobeState() {
        // At orbital scale the atlas is fully averaged. Sky light and fog
        // supply all time-dependent terrain color and are compared directly.
        // Keep translation, projections, geometry, mask and viewport identity.
        int timeWord = COMPOSITE_KEY_SIZE - 10;
        int visibilityWord = COMPOSITE_KEY_SIZE - 6;
        for (int i = 12; i < COMPOSITE_KEY_SIZE; ++i) {
            if (i == timeWord || i == timeWord + 1 || i == visibilityWord || i == visibilityWord + 1) continue;
            if (compositeKey[i] != cachedCompositeKey[i]) return false;
        }
        return true;
    }

    private static boolean globeInsideFrame(Matrix4f vp, float eyeRadius, float bound) {
        return insideSpherePlane(vp.m03+vp.m00, vp.m13+vp.m10, vp.m23+vp.m20, vp.m33+vp.m30, eyeRadius, bound)
                && insideSpherePlane(vp.m03-vp.m00, vp.m13-vp.m10, vp.m23-vp.m20, vp.m33-vp.m30, eyeRadius, bound)
                && insideSpherePlane(vp.m03+vp.m01, vp.m13+vp.m11, vp.m23+vp.m21, vp.m33+vp.m31, eyeRadius, bound)
                && insideSpherePlane(vp.m03-vp.m01, vp.m13-vp.m11, vp.m23-vp.m21, vp.m33-vp.m31, eyeRadius, bound);
    }

    private static boolean insideSpherePlane(double x, double y, double z, double w, float height, float radius) {
        return w - y * height > radius * Math.sqrt(x*x + y*y + z*z);
    }

    private static int putLong(int[] key,int index,long value){key[index++]=(int)value;key[index++]=(int)(value>>>32);return index;}
    private static boolean sameCompositeKey(int[] a,int[] b){
        for(int i=0;i<COMPOSITE_KEY_SIZE;i++)if(a[i]!=b[i])return false;
        return true;
    }

    private void ensureCompositeTextures(int width,int height){
        int previous=glGetInteger(GL_TEXTURE_BINDING_2D);
        if(compositeColorTex==0)compositeColorTex=glGenTextures();
        glBindTexture(GL_TEXTURE_2D,compositeColorTex);
        if(compositeWidth!=width||compositeHeight!=height){
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,width,height,0,GL_RGBA,GL_UNSIGNED_BYTE,(ByteBuffer)null);
        }
        if(compositeDepthTex==0)compositeDepthTex=glGenTextures();
        glBindTexture(GL_TEXTURE_2D,compositeDepthTex);
        if(compositeWidth!=width||compositeHeight!=height){
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D,0,GL_DEPTH_COMPONENT24,width,height,0,GL_DEPTH_COMPONENT,GL_UNSIGNED_INT,(ByteBuffer)null);
        }
        compositeWidth=width;compositeHeight=height;glBindTexture(GL_TEXTURE_2D,previous);
    }

    private void captureScreenComposite(boolean globe){
        ensureCompositeTextures(compositeViewport.get(2),compositeViewport.get(3));
        int active=glGetInteger(GL_ACTIVE_TEXTURE);glActiveTexture(GL_TEXTURE0);
        int previous=glGetInteger(GL_TEXTURE_BINDING_2D);
        glBindTexture(GL_TEXTURE_2D,compositeColorTex);glCopyTexSubImage2D(GL_TEXTURE_2D,0,0,0,0,0,compositeWidth,compositeHeight);
        glBindTexture(GL_TEXTURE_2D,compositeDepthTex);glCopyTexSubImage2D(GL_TEXTURE_2D,0,0,0,0,0,compositeWidth,compositeHeight);
        glBindTexture(GL_TEXTURE_2D,previous);glActiveTexture(active);
        System.arraycopy(compositeKey,0,cachedCompositeKey,0,COMPOSITE_KEY_SIZE);
        compositeSourceGlobe = globe && Matrix4f.invert(compositeTarget, compositeSourceInverse) != null;
        if (compositeSourceGlobe) {
            compositeSource.load(compositeTarget);
            ++screenCompositeGlobeCaptures;
        }
        compositeValid=true;candidateCompositeValid=false;candidateCompositeFrames=0;++screenCompositeCaptures;
    }

    private void drawHorizonBackground(FloatBuffer modelView, FloatBuffer gameProjection, float[] fogColor,
                                       boolean viewAlreadyInverted) {
        if (!viewAlreadyInverted) {
            inverseView.load(modelView);
            modelView.position(0);
            inverseView.invert();
        }
        inverseProjection.load(gameProjection);
        gameProjection.position(0);
        inverseProjection.invert();
        inverseProjectionData.clear();
        inverseProjection.store(inverseProjectionData);
        inverseProjectionData.flip();
        glUniformMatrix4(uInverseProjection, false, inverseProjectionData);
        rotation.clear();
        rotation.put(inverseView.m00).put(inverseView.m01).put(inverseView.m02);
        rotation.put(inverseView.m10).put(inverseView.m11).put(inverseView.m12);
        rotation.put(inverseView.m20).put(inverseView.m21).put(inverseView.m22).flip();
        glUniformMatrix3(uEyeToWorld, false, rotation);
        glUniform4f(uFogColor, fogColor[0], fogColor[1], fogColor[2], 1f);
        glUniform1i(uBackground, 1);
        glPushAttrib(GL_DEPTH_BUFFER_BIT | GL_COLOR_BUFFER_BIT | GL_ENABLE_BIT);
        glDisable(GL_CULL_FACE);
        glDisable(GL_ALPHA_TEST);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_STENCIL_TEST);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_LEQUAL);
        glDepthMask(false);
        glColorMask(true, true, true, true);
        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glBindVertexArray(0);
        glPopAttrib();
        glUniform1i(uBackground, 0);
    }

    private void replayScreenComposite(boolean reproject, FloatBuffer modelView, FloatBuffer gameProjection,
                                       float[] fogColor, boolean fogEnabled){
        int previousProgram=glGetInteger(GL_CURRENT_PROGRAM),previousVao=glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int previousActive=glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);int previousColor=glGetInteger(GL_TEXTURE_BINDING_2D);
        glActiveTexture(GL_TEXTURE0+1);int previousDepth=glGetInteger(GL_TEXTURE_BINDING_2D);
        glPushAttrib(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT|GL_ENABLE_BIT|GL_TEXTURE_BIT);
        if (fogEnabled) {
            if (optimize) {
                glUseProgram(program);
                drawHorizonBackground(modelView, gameProjection, fogColor, false);
            } else if (backdrop.begin(makamys.neodymium.lod.LodSettings.radius())) {
                backdrop.end();
            }
        }
        glDisable(GL_BLEND);glDisable(GL_ALPHA_TEST);glDisable(GL_CULL_FACE);glDisable(GL_SCISSOR_TEST);glDisable(GL_STENCIL_TEST);
        glEnable(GL_DEPTH_TEST);glDepthFunc(GL_ALWAYS);glDepthMask(true);glColorMask(true,true,true,true);
        glUseProgram(compositeProgram);
        glUniform1i(uCompositeReproject,reproject?1:0);
        if (reproject) {
            compositeMatrix.clear(); compositeToSource.store(compositeMatrix); compositeMatrix.flip();
            glUniformMatrix4(uCompositeToSource,false,compositeMatrix);
            compositeMatrix.clear(); compositeToTarget.store(compositeMatrix); compositeMatrix.flip();
            glUniformMatrix4(uCompositeToTarget,false,compositeMatrix);
        }
        glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,compositeColorTex);glUniform1i(uCompositeColor,0);
        glActiveTexture(GL_TEXTURE0+1);glBindTexture(GL_TEXTURE_2D,compositeDepthTex);glUniform1i(uCompositeDepth,1);
        glBindVertexArray(vao);glDrawArrays(GL_TRIANGLE_STRIP,0,4);glBindVertexArray(previousVao);
        glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,previousColor);
        glActiveTexture(GL_TEXTURE0+1);glBindTexture(GL_TEXTURE_2D,previousDepth);
        glActiveTexture(previousActive);glUseProgram(previousProgram);glPopAttrib();
    }

    public void draw(List<LodTile> tiles, FloatBuffer modelView, FloatBuffer proj, FloatBuffer gameProjection, float offX, float offY, float offZ,
                     float[] fogColor, float fogStart, float fogEnd, int fogMode, float fogDensity, boolean fogEnabled, float linearFogStrength,
                     int skyLightRgb, int anchorChunkX, int anchorChunkZ, int camChunkX, int camChunkZ, float realFar,
                     boolean flatTerrain, float waterYOffset,long visibilityRevision,boolean stableGlobe) {
        int compositeAction=screenCompositeAction(tiles,modelView,proj,gameProjection,offX,offY,offZ,fogColor,fogStart,fogEnd,fogMode,
                fogDensity,fogEnabled,linearFogStrength,skyLightRgb,anchorChunkX,anchorChunkZ,camChunkX,camChunkZ,realFar,flatTerrain,waterYOffset,visibilityRevision,stableGlobe);
        if(compositeAction==1||compositeAction==4){
            replayScreenComposite(compositeAction==4,modelView,gameProjection,fogColor,fogEnabled);
            submittedVertices=submittedDraws=0;
            return;
        }
        boolean captureComposite=compositeAction>=2;
        long commandStart=LodWorkTrace.begin();
        prepareGroups(tiles,visibilityRevision);
        LodWorkTrace.end(LodWorkTrace.Op.COMMANDS,commandStart);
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
            commandStart=LodWorkTrace.begin();
            prepareDraws(eyeX,eyeY,eyeZ,reflected,visibilityRevision);
            LodWorkTrace.end(LodWorkTrace.Op.COMMANDS,commandStart);
            submittedVertices=cachedVertices;submittedDraws=submittedIndirectDraws;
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
        glUniform1f(uLinearFogStrength,linearFogStrength);
        glUniform1i(uFogEnabled, fogEnabled ? 1 : 0);
        glUniform3f(uSkyLight, ((skyLightRgb >> 16) & 255) / 255f, ((skyLightRgb >> 8) & 255) / 255f, (skyLightRgb & 255) / 255f);
        glUniform1i(uOpaqueDepth,3);
        glUniform1i(uWaterSurfacePass,0);
        glUniform1i(uClipWorld,LodWorldBounds.touchesBoundary(eyeX,eyeZ,LodSettings.radius())?1:0);
        glUniform1i(uMask, 7);
        glUniform2i(uAnchorChunk, geometryAnchorX>>4, geometryAnchorZ>>4);
        glUniform2i(uCamChunk, camChunkX, camChunkZ);
        glUniform1f(uRealFar, realFar);
        glUniform1i(uFlatTerrain, flatTerrain ? 1 : 0);
        glUniform1i(uDetailColors,LodLoading.detailColors?1:0);
        if(flatTerrain)glUniform1f(uFlatTextureEnd, Math.max(400,320+makamys.neodymium.config.Config.lodQuality));
        glUniform1f(uWaterYOffset, waterYOffset);
        float eyeRadius = WorldCurvature.radiusAtEye(-offY);
        glUniform2f(uCurvatureRadius, eyeRadius, WorldCurvature.surfaceRadius(eyeRadius, -offY));
        if(optimize){
            if(fogEnabled){
                // The same horizon blend, using the already-bound LOD program and
                // supplied view matrix instead of a second program and GL queries.
                drawHorizonBackground(modelView, gameProjection, fogColor, indexed);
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
            maskDirty = false;++maskTextureRevision;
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
        RendererGpuProfiler.Span opaqueTiming=RendererGpuProfiler.begin("lod-opaque");
        LodAimTrace audit=LodWorkTrace.ENABLED?LodAimTrace.active:null;
        boolean deferRims=audit!=null&&audit.inspectRims();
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
                int first=BATCH_THIN_DRAWS?origin.batchedFirst:origin.commandFirst;
                int draws=BATCH_THIN_DRAWS?origin.batchedCount:origin.words/5;
                if(draws>0)org.lwjgl.opengl.ARBMultiDrawIndirect.glMultiDrawElementsIndirect(GL_TRIANGLES,GL_UNSIGNED_SHORT,
                        (long)first*20,draws,0);
            }else{
                firsts.clear();counts.clear();
                for(LodTile tile:origin.tiles)if(tile.fullDraw()){firsts.put(tile.gpuFirstVertex+tile.gpuWaterVertices);counts.put(tile.gpuVertexCount-tile.gpuWaterVertices);submittedVertices+=tile.gpuVertexCount-tile.gpuWaterVertices;}
                firsts.flip();counts.flip();glMultiDrawArrays(GL_TRIANGLES,firsts,counts);submittedDraws+=firsts.remaining();
            }
            for(LodTile tile:origin.partialTiles)
                drawPartialParent(tile,eyeX,eyeY,eyeZ,reflected,deferRims);
        }
        if(deferRims){
            // Diagnostic only. Draw exactly the same opaque faces just
            // after all ordinary surfaces and before the transparent pass.
            audit.beforeRims();
            long before=cutRimQuads;
            for(int gi=0;gi<originCount;++gi){
                OriginGroup origin=originPool.get(gi);
                if(origin.partialMembers==0)continue;
                glUniform3f(uRenderOffset,offX+(origin.x-anchorChunkX*16),offY,offZ+(origin.z-anchorChunkZ*16));
                glUniform2i(uAnchorChunk,origin.x>>4,origin.z>>4);
                for(LodTile tile:origin.partialTiles){
                    setParentMask(tile);
                    drawRims(tile,eyeX,eyeZ);
                }
            }
            glUniform1i(uFallbackMask,FULL_DRAW_MASK);
            audit.afterRims(cutRimQuads-before);
        }
        RendererGpuProfiler.end(opaqueTiming);
        RendererGpuProfiler.Span waterTiming=RendererGpuProfiler.begin("lod-water-with-depth-copy");
        drawWaterSurfaces(offX,offY,offZ,anchorChunkX,anchorChunkZ);
        RendererGpuProfiler.end(waterTiming);
        if(packedMaterials){
            glBindTexture(GL_TEXTURE_BUFFER,previousMaterials);
            glActiveTexture(GL_TEXTURE0);
        }
        if(indexed)glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,0);
        glBindVertexArray(0);
        checkGl("terrain draw");
        RendererGpuProfiler.Span depthTiming=RendererGpuProfiler.begin("lod-depth-handoff");
        resolveDepth(modelView,proj,gameProjection,offX,offY,offZ,anchorChunkX,anchorChunkZ,camChunkX,camChunkZ,realFar,tiles);
        RendererGpuProfiler.end(depthTiming);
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
        if(captureComposite)captureScreenComposite(compositeAction==3);
    }
}

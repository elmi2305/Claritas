/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

import makamys.neodymium.util.Util;
import org.lwjgl.BufferUtils;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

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

/** GPU resources of the LOD renderer: vertex storage, shader, real-chunk mask. Client (GL) thread only. */
public final class LodGpu {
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
    private static final int INITIAL_VERTICES = 2 << 20;        // 48 MiB at 24 bytes/vertex
    private static final int MAX_VERTICES = 64 << 20;           // 1.5 GiB ceiling

    private final boolean optimize=makamys.neodymium.config.Config.lodOptimize;
    private final boolean indexed=optimize && (org.lwjgl.opengl.GLContext.getCapabilities().OpenGL43 || org.lwjgl.opengl.GLContext.getCapabilities().GL_ARB_multi_draw_indirect);
    private final java.util.Set<LodTile> resident=new java.util.HashSet<>();
    private final java.util.List<LodTile> drawCache=new java.util.ArrayList<>();
    private int[] cachedFirst=new int[0],cachedCount=new int[0],cachedMask=new int[0];
    private long[] cachedLayout=new long[0];
    private int indirectDrawCount,cachedVertices,maxCommandQuads;
    public int submittedVertices,submittedDraws;
    private int quadEbo,quadCapacity,indirect,indirectWords;
    private IntBuffer drawCommands;
    private long lastMutation,lastMaintenance;
    public long commandBuilds,commandReuses,compactions;
    public boolean indexed(){return indexed;}
    public int triangleCount(int vertices){return indexed?vertices/2:vertices/3;}
    public long indexBytes(){return (long)quadCapacity*6*2;}
    public long commandBytes(){return (long)indirectWords*4;}
    private int program;
    private int uModelView, uProj, uRenderOffset, uFogColor, uFogStartEnd, uFogMode, uFogDensity, uSkyLight,
            uMask, uAnchorChunk, uCamChunk, uFogEnabled, uAtlas, uIcons, uRealFar, uLightmap,
            uFlatTerrain, uFlatTextureEnd, uWaterYOffset;

    // Icon table: per texture icon its atlas rectangle and average colors (see LodColors)
    private int iconTex;
    private int iconTexVersion = -1;

    private int vao, vbo;
    private int capacity;   // in vertices
    private int used;       // in vertices
    /** Free ranges, start -> length (in vertices). */
    private final TreeMap<Integer, Integer> free = new TreeMap<>();

    private int maskTex;
    final byte[] mask = new byte[MASK_SIZE * MASK_SIZE];
    boolean maskDirty = true;
    private final ByteBuffer maskBuf = BufferUtils.createByteBuffer(MASK_SIZE * MASK_SIZE);

    private ByteBuffer staging = BufferUtils.createByteBuffer(256 * 1024);
    private IntBuffer firsts = BufferUtils.createIntBuffer(4096);
    private IntBuffer counts = BufferUtils.createIntBuffer(4096);
    private final FloatBuffer projBuf = BufferUtils.createFloatBuffer(16);

    public boolean init() {
        program = compile();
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
        uEyeToWorld=glGetUniformLocation(program,"eyeToWorld");
        uInverseProjection=glGetUniformLocation(program,"inverseProjection");
        uAtlas = glGetUniformLocation(program, "atlas");
        uIcons = glGetUniformLocation(program, "icons");
        uLightmap = glGetUniformLocation(program, "lightmap");
        iconTex = glGenTextures();

        capacity = optimize ? 1<<18 : INITIAL_VERTICES;
        vbo = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, (long) capacity * LodMesher.VERTEX_BYTES, GL_STATIC_DRAW);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        free.put(0, capacity);
        vao = glGenVertexArrays();
        setupVao();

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

    private void setupVao() {
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, LodMesher.VERTEX_BYTES, 0);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, true, LodMesher.VERTEX_BYTES, 12);
        glEnableVertexAttribArray(2);
        glVertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, true, LodMesher.VERTEX_BYTES, 16);
        glEnableVertexAttribArray(3);
        glVertexAttribIPointer(3, 1, GL_UNSIGNED_INT, LodMesher.VERTEX_BYTES, 20);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
    }

    private static int compile() {
        return compile("lod");
    }
    private static int compile(String name) {
        int vs = shader(GL_VERTEX_SHADER, Util.readFile("shaders/"+name+".vert"));
        int fs = shader(GL_FRAGMENT_SHADER, Util.readFile("shaders/"+name+".frag"));
        if (vs == 0 || fs == 0)
            return 0;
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
        backdrop.close();
        if(depthProgram!=0)glDeleteProgram(depthProgram);
        if(depthTex!=0)glDeleteTextures(depthTex);
        depthProgram=depthTex=depthWidth=depthHeight=0;
        if(quadEbo!=0)glDeleteBuffers(quadEbo);if(indirect!=0)glDeleteBuffers(indirect);
        resident.clear();drawCache.clear();
        if (program != 0)
            glDeleteProgram(program);
        if (vao != 0)
            glDeleteVertexArrays(vao);
        if (vbo != 0)
            glDeleteBuffers(vbo);
        if (maskTex != 0)
            glDeleteTextures(maskTex);
        if (iconTex != 0)
            glDeleteTextures(iconTex);
        iconTex = 0;
        iconTexVersion = -1;
        program = vao = vbo = maskTex = 0;
        free.clear();
        used = 0;
    }

    public long usedBytes() {
        return (long) used * LodMesher.VERTEX_BYTES;
    }

    public long capacityBytes() {
        return (long) capacity * LodMesher.VERTEX_BYTES;
    }

    /** Uploads a built mesh for a tile, replacing its previous mesh. */
    public boolean upload(LodTile t, LodMesher.Result r) {
        release(t);
        t.gpuFaceCounts=r.faceCounts;t.gpuBounds=r.bounds;++t.gpuLayoutRevision;
        t.meshMinY = r.minY;
        t.meshMaxY = r.maxY;
        if (r.vertexCount == 0) {
            t.gpuFirstVertex = Integer.MAX_VALUE; // "has a mesh", but nothing to draw
            t.gpuVertexCount = 0;
            return true;
        }
        int first = allocate(r.vertexCount);
        if (first < 0)
            return false;
        if (staging.capacity() < r.data.length)
            staging = BufferUtils.createByteBuffer(Integer.highestOneBit(r.data.length) << 1);
        staging.clear();
        staging.put(r.data);
        staging.flip();
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferSubData(GL_ARRAY_BUFFER, (long) first * LodMesher.VERTEX_BYTES, staging);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        t.gpuFirstVertex = first;
        t.gpuVertexCount = r.vertexCount;
        if(optimize){resident.add(t);lastMutation=System.currentTimeMillis();}
        return true;
    }

    /** Frees a tile's GPU storage. */
    public void release(LodTile t) {
        if(optimize && resident.remove(t))lastMutation=System.currentTimeMillis();
        if (t.gpuFirstVertex >= 0 && t.gpuFirstVertex != Integer.MAX_VALUE && t.gpuVertexCount > 0)
            freeRange(t.gpuFirstVertex, t.gpuVertexCount);
        t.gpuFirstVertex = -1;
        t.gpuVertexCount = 0;
    }

    private int allocate(int n) {
        for (int attempt = 0; attempt < (optimize?3:2); attempt++) {
            for (Map.Entry<Integer, Integer> e : free.entrySet()) {
                if (e.getValue() >= n) {
                    int start = e.getKey(), len = e.getValue();
                    free.remove(start);
                    if (len > n)
                        free.put(start + n, len - n);
                    used += n;
                    return start;
                }
            }
            if(optimize && capacity-used>=n){compact(capacity);continue;}
            if (!grow())
                return -1;
        }
        return -1;
    }

    private void freeRange(int start, int n) {
        used -= n;
        Map.Entry<Integer, Integer> lower = free.floorEntry(start);
        if (lower != null && lower.getKey() + lower.getValue() == start) {
            start = lower.getKey();
            n += lower.getValue();
            free.remove(lower.getKey());
        }
        Integer nextLen = free.get(start + n);
        if (nextLen != null) {
            free.remove(start + n);
            n += nextLen;
        }
        free.put(start, n);
    }

    /** Keep all live meshes; only their GPU addresses change. No CPU readback. */
    private void compact(int target) {
        java.util.List<LodTile> live=new java.util.ArrayList<>(resident);
        live.sort(java.util.Comparator.comparingInt(t->t.gpuFirstVertex));
        int next=glGenBuffers();glBindBuffer(GL_COPY_WRITE_BUFFER,next);
        glBufferData(GL_COPY_WRITE_BUFFER,(long)target*LodMesher.VERTEX_BYTES,GL_STATIC_DRAW);
        glBindBuffer(GL_COPY_READ_BUFFER,vbo);int cursor=0;
        for(LodTile tile:live){
            glCopyBufferSubData(GL_COPY_READ_BUFFER,GL_COPY_WRITE_BUFFER,(long)tile.gpuFirstVertex*LodMesher.VERTEX_BYTES,(long)cursor*LodMesher.VERTEX_BYTES,(long)tile.gpuVertexCount*LodMesher.VERTEX_BYTES);
            tile.gpuFirstVertex=cursor;cursor+=tile.gpuVertexCount;
        }
        glBindBuffer(GL_COPY_READ_BUFFER,0);glBindBuffer(GL_COPY_WRITE_BUFFER,0);
        glDeleteBuffers(vbo);vbo=next;capacity=target;used=cursor;
        free.clear();if(cursor<capacity)free.put(cursor,capacity-cursor);
        setupVao();++compactions;
    }
    /** Trim only after edits/uploads settle, with hysteresis and a cooldown. */
    public void maintain(long now){
        if(!optimize||now-lastMutation<2000||now-lastMaintenance<3000)return;
        lastMaintenance=now;
        int quantum=1<<18; // 6 MiB pages; retain at least 12.5% headroom after settling.
        int want=Math.max(quantum,((used+used/8+quantum-1)/quantum)*quantum);
        if(want<=capacity*3/4)compact(want);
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
            if(indirectDrawCount>0){
                int last=(indirectDrawCount-1)*5,previous=drawCommands.get(last)/6*4;
                if(drawCommands.get(last+3)+previous==first && previous<65536){
                    int join=Math.min(count,65536-previous);
                    drawCommands.put(last,(previous+join)/4*6);maxCommandQuads=Math.max(maxCommandQuads,(previous+join)/4);
                    first+=join;count-=join;continue;
                }
            }
            int take=Math.min(count,65536);
            if(drawCommands.remaining()<5){
                IntBuffer larger=BufferUtils.createIntBuffer(drawCommands.capacity()*2);drawCommands.flip();larger.put(drawCommands);drawCommands=larger;
            }
            drawCommands.put(take/4*6).put(1).put(0).put(first).put(0);++indirectDrawCount;
            maxCommandQuads=Math.max(maxCommandQuads,take/4);first+=take;count-=take;
        }
    }
    private void prepareDraws(List<LodTile> tiles,float x,float y,float z,boolean reflected){
        boolean same=drawCache.size()==tiles.size();
        if(same)for(int i=0;i<tiles.size();i++){LodTile tile=tiles.get(i);int mask=reflected?127:faceMask(tile,x,y,z);if(drawCache.get(i)!=tile||cachedFirst[i]!=tile.gpuFirstVertex||cachedCount[i]!=tile.gpuVertexCount||cachedLayout[i]!=tile.gpuLayoutRevision||cachedMask[i]!=mask){same=false;break;}}
        if(same){++commandReuses;return;}++commandBuilds;
        int n=tiles.size();drawCache.clear();drawCache.addAll(tiles);
        cachedFirst=new int[n];cachedCount=new int[n];cachedMask=new int[n];cachedLayout=new long[n];
        if(drawCommands==null||drawCommands.capacity()<n*35)drawCommands=BufferUtils.createIntBuffer(Math.max(256,Integer.highestOneBit(Math.max(1,n*35-1))<<1));
        drawCommands.clear();indirectDrawCount=0;cachedVertices=0;maxCommandQuads=1;
        for(int i=0;i<n;i++){
            LodTile tile=tiles.get(i);int mask=reflected?127:faceMask(tile,x,y,z);
            cachedFirst[i]=tile.gpuFirstVertex;cachedCount[i]=tile.gpuVertexCount;cachedMask[i]=mask;cachedLayout[i]=tile.gpuLayoutRevision;
            if(tile.gpuFaceCounts==null){appendRange(tile.gpuFirstVertex,tile.gpuVertexCount);cachedVertices+=tile.gpuVertexCount;continue;}
            int at=tile.gpuFirstVertex;
            for(int part=0;part<7;++part){int count=tile.gpuFaceCounts[part];if((mask&(1<<part))!=0 && count>0){appendRange(at,count);cachedVertices+=count;}at+=count;}
        }
        drawCommands.flip();indirectWords=drawCommands.remaining();ensureQuadIndices(maxCommandQuads);
        if(indirect==0)indirect=glGenBuffers();
        glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,indirect);
        glBufferData(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,drawCommands,GL_STATIC_DRAW);
        glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,0);
    }
    private boolean grow() {
        if (capacity >= MAX_VERTICES)
            return false;
        int newCap = Math.min(MAX_VERTICES, capacity * 2);
        int nb = glGenBuffers();
        glBindBuffer(GL_COPY_WRITE_BUFFER, nb);
        glBufferData(GL_COPY_WRITE_BUFFER, (long) newCap * LodMesher.VERTEX_BYTES, GL_STATIC_DRAW);
        glBindBuffer(GL_COPY_READ_BUFFER, vbo);
        glCopyBufferSubData(GL_COPY_READ_BUFFER, GL_COPY_WRITE_BUFFER, 0, 0, (long) capacity * LodMesher.VERTEX_BYTES);
        glBindBuffer(GL_COPY_READ_BUFFER, 0);
        glBindBuffer(GL_COPY_WRITE_BUFFER, 0);
        glDeleteBuffers(vbo);
        vbo = nb;
        freeRange(capacity, newCap - capacity);
        used += newCap - capacity; // freeRange subtracted it
        capacity = newCap;
        setupVao();
        return true;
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

    /** Preserve precise LOD self-occlusion, then translate its depth once for native terrain.
     * A GPU depth copy and one screen quad avoid drawing every terrain vertex twice. */
    private void resolveDepth(FloatBuffer modelView,FloatBuffer proj,FloatBuffer nativeProj,
                              float offX,float offY,float offZ,int anchorX,int anchorZ,int camX,int camZ,float realFar) {
        net.minecraft.src.Minecraft mc=net.minecraft.src.Minecraft.getMinecraft();
        int w=mc.displayWidth,h=mc.displayHeight;
        glActiveTexture(GL_TEXTURE0+4);
        int previous=glGetInteger(GL_TEXTURE_BINDING_2D);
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

    public void draw(List<LodTile> tiles, FloatBuffer modelView, FloatBuffer proj, FloatBuffer gameProjection, float offX, float offY, float offZ,
                     float[] fogColor, float fogStart, float fogEnd, int fogMode, float fogDensity, boolean fogEnabled,
                     int skyLightRgb, int anchorChunkX, int anchorChunkZ, int camChunkX, int camChunkZ, float realFar,
                     boolean flatTerrain, float waterYOffset) {
        int n = 0;
        for (LodTile t : tiles)
            if (t.gpuVertexCount > 0)
                n++;
        if (n == 0){submittedVertices=submittedDraws=0;return;}
        if (firsts.capacity() < n) {
            firsts = BufferUtils.createIntBuffer(Integer.highestOneBit(n) << 1);
            counts = BufferUtils.createIntBuffer(firsts.capacity());
        }
        if(indexed){
            inverseView.load(modelView);modelView.position(0);inverseView.invert();
            prepareDraws(tiles,inverseView.m30-offX,inverseView.m31-offY,inverseView.m32-offZ,inverseView.determinant()<0);
            submittedVertices=cachedVertices;submittedDraws=indirectDrawCount;
        }
        else {
        firsts.clear();
        counts.clear();
        for (LodTile t : tiles) {
            if (t.gpuVertexCount > 0) {
                firsts.put(t.gpuFirstVertex);
                counts.put(t.gpuVertexCount);
            }
        }
        firsts.flip();
        counts.flip();
        submittedVertices=0;for(LodTile tile:tiles)submittedVertices+=tile.gpuVertexCount;
        submittedDraws=n;
        }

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
        glUniformMatrix4(uModelView, false, modelView);
        glUniformMatrix4(uProj, false, proj);
        glUniform3f(uRenderOffset, offX, offY, offZ);
        glUniform4f(uFogColor, fogColor[0], fogColor[1], fogColor[2], 1f);
        glUniform2f(uFogStartEnd, fogStart, fogEnd);
        glUniform1i(uFogMode, fogMode);
        glUniform1i(uRadialFog,org.lwjgl.opengl.GLContext.getCapabilities().GL_NV_fog_distance && glGetInteger(34138)==34139?1:0);
        glUniform1f(uFogDensity, fogDensity);
        glUniform1i(uFogEnabled, fogEnabled ? 1 : 0);
        glUniform3f(uSkyLight, ((skyLightRgb >> 16) & 255) / 255f, ((skyLightRgb >> 8) & 255) / 255f, (skyLightRgb & 255) / 255f);
        glUniform1i(uMask, 7);
        glUniform2i(uAnchorChunk, anchorChunkX, anchorChunkZ);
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

        glBindVertexArray(vao);
        if(indexed){
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,quadEbo);
            glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,indirect);
            org.lwjgl.opengl.ARBMultiDrawIndirect.glMultiDrawElementsIndirect(GL_TRIANGLES,GL_UNSIGNED_SHORT,0L,indirectDrawCount,0);
            glBindBuffer(org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER,0);
        }else glMultiDrawArrays(GL_TRIANGLES, firsts, counts);
        glBindVertexArray(0);
        resolveDepth(modelView,proj,gameProjection,offX,offY,offZ,anchorChunkX,anchorChunkZ,camChunkX,camChunkZ,realFar);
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

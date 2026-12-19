/*
 * Adapted from BTW-Community/Neodymium v0.4.1, commit
 * 600e29a4d1877bec9ca02e9e23970bac42b1fcfc.
 * Copyright (C) 2022 makamys and Neodymium contributors.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Direct BTW base-source integration; see third_party/NEODYMIUM.md.
 */
package makamys.neodymium.renderer;

import makamys.neodymium.Compat;
import makamys.neodymium.Neodymium;
import makamys.neodymium.lod.LodHooks;
import makamys.neodymium.config.Config;
import makamys.neodymium.ducks.NeodymiumWorldRenderer;
import makamys.neodymium.renderer.Mesh.GPUStatus;
import makamys.neodymium.renderer.attribs.AttributeSet;
import makamys.neodymium.util.*;
import makamys.neodymium.util.Util;
import net.minecraft.src.*;
import org.lwjgl.BufferUtils;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.*;
import org.lwjgl.util.vector.Matrix4f;
import org.lwjgl.util.vector.Vector4f;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.atomic.AtomicInteger;

import static makamys.neodymium.Constants.VERSION;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL14.glMultiDrawArrays;
import static org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15.glBindBuffer;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.glBindVertexArray;

/**
 * The main renderer class.
 */
public class NeoRenderer {

    public boolean hasInited = false;
    private final Set<Mesh> deferredNativeMeshes=new LinkedHashSet<>();
    private long nextManagerAllocationNanos;
    public int pendingGpuUploads(){return deferredNativeMeshes.size();}
    public void appendPendingSections(makamys.neodymium.lod.LodPendingSections target){
        for(Mesh mesh:deferredNativeMeshes)target.add(mesh.x,mesh.y,mesh.z);
    }
    public boolean hasPendingGpuColumnNear(int cx,int cz){
        for(Mesh mesh:deferredNativeMeshes)
            if(Math.abs((long)mesh.x-cx)<=1&&Math.abs((long)mesh.z-cz)<=1)return true;
        return false;
    }
    public boolean hasPendingGpuColumnNear(int cx,int cz,int minY,int maxY){
        return hasPendingGpuVolume(cx-1,cx+1,cz-1,cz+1,minY,maxY);
    }
    public boolean hasPendingGpuVolume(int minCx,int maxCx,int minCz,int maxCz,int minY,int maxY){
        if(maxCx<minCx||maxCz<minCz||maxY<=minY)return true;
        long low=(long)minY-1,high=(long)maxY+1;
        for(Mesh mesh:deferredNativeMeshes){
            long y=(long)mesh.y*16;
            if(y+16>low&&y<high&&mesh.x>=minCx&&mesh.x<=maxCx&&mesh.z>=minCz&&mesh.z<=maxCz)return true;
        }
        return false;
    }
    public boolean isFirstPass = true;
    public boolean destroyPending;
    public boolean reloadPending;
    public final boolean indexedTerrain=Config.optimize&&Config.indexedQuads
            &&(GLContext.getCapabilities().OpenGL43||GLContext.getCapabilities().GL_ARB_multi_draw_indirect);

    private static boolean[] wasDown = new boolean[256];

    public boolean renderWorld;
    public boolean rendererActive;
    private boolean showMemoryDebugger;

    public boolean forceRenderFog;
    public boolean hasIncompatibilities;

    private boolean fogEnabled;

    private int[] shaderProgramsFog = new int[4];
    private int[] shaderProgramsNoFog = new int[4];
    private final Map<Integer, ShaderUniforms> uniformCache = new HashMap<>();
    private static final class ShaderUniforms {
        final int modelView,proj,viewport,fogColor,fogStartEnd,fogMode,fogDensity,radialFog,lightTex,useLightmap,atlas,renderOffset,positionScale,horizontalFogBlend,terrainYOffset,curvatureRadius;
        ShaderUniforms(int p) {
            modelView=glGetUniformLocation(p,"modelView");proj=glGetUniformLocation(p,"proj");viewport=glGetUniformLocation(p,"viewport");
            fogColor=glGetUniformLocation(p,"fogColor");fogStartEnd=glGetUniformLocation(p,"fogStartEnd");fogMode=glGetUniformLocation(p,"fogMode");
            fogDensity=glGetUniformLocation(p,"fogDensity");radialFog=glGetUniformLocation(p,"radialFog");lightTex=glGetUniformLocation(p,"lightTex");
            useLightmap=glGetUniformLocation(p,"useLightmap");atlas=glGetUniformLocation(p,"atlas");renderOffset=glGetUniformLocation(p,"renderOffset");
            positionScale=glGetUniformLocation(p,"positionScale");
            horizontalFogBlend=glGetUniformLocation(p,"horizontalFogBlend");
            terrainYOffset=glGetUniformLocation(p,"terrainYOffset");
            curvatureRadius=glGetUniformLocation(p,"curvatureRadius");
        }
    }
    private ShaderUniforms cachedUniforms(int p) {
        return Config.lodEnabled && Config.lodOptimize ? uniformCache.computeIfAbsent(p,ShaderUniforms::new) : null;
    }
    private List<GPUMemoryManager> mems = new ArrayList<>();
    private Map<Integer, List<GPUMemoryManager>> memMap = new HashMap<>();
    private AttributeSet attributes;

    private Map<ChunkCoordIntPair, NeoRegion> loadedRegionsMap = new HashMap<>();
    private List<NeoRegion> loadedRegionsList = new ArrayList<>();

    public World world;

    // Eye position in world space
    private double eyePosX;
    private double eyePosY;
    private double eyePosZ;

    // Eye position in world space, transformed by model-view matrix (takes third person camera offset into account)
    private double eyePosXT;
    private double eyePosYT;
    private double eyePosZT;

    // eyePos?T divided by 16 
    int eyePosXTDiv;
    int eyePosYTDiv;
    int eyePosZTDiv;

    private int renderedMeshesRender, renderedPolygonsRender;
    private int renderedMeshesShadow, renderedPolygonsShadow;
    private long commandRevision, builtCommands=-1, builtVisibility=-1;
    private long commandBuilds,commandReuses;
    private double sortedEyeX=Double.NaN,sortedEyeY,sortedEyeZ;
    private int builtEyeX,builtEyeY,builtEyeZ;
    private long builtFrustum=-1;
    private boolean builtCull,builtIndirect;
    public void invalidateCommands() {++commandRevision;}

    public NeoRenderer(World world) {
        this.world = world;
        if (shouldRenderInWorld(world)) {
            hasInited = init();
        }

        renderWorld = true;
        rendererActive = true;
    }

    Vector4f transformedOrigin = new Vector4f();


    private int gcCounter = 0;
    public int preRenderSortedRenderers(int renderPass, double alpha, WorldRenderer[] sortedWorldRenderers) {
        if (!hasInited)
            return 0;

        var mc = Minecraft.getMinecraft();
        var opaquePass = renderPass == 0;
        var isShadowPass = Compat.isShadersShadowPass();
        var shouldRender = rendererActive && renderWorld;

        if (isFirstPass) {
            mainLoop();
        }

        var rendered = 0;
        if (shouldRender) {
            updateGLValues();
            if (opaquePass) {
                updateEyePos(alpha);
                if(!isShadowPass )
                    makamys.neodymium.lod.LodManager.prepareNativeMask();
                if(!Config.optimize) {
                    sortMeshes(frameCounter%100==0,frameCounter%Config.sortFrequency==0);
                    initIndexBuffers(isShadowPass);++commandBuilds;
                } else {
                boolean moved=eyePosX!=sortedEyeX||eyePosY!=sortedEyeY||eyePosZ!=sortedEyeZ;
                boolean changed=builtCommands!=commandRevision;
                if (!isShadowPass && (moved||changed)) {
                    sortMeshes(true,true);
                    sortedEyeX=eyePosX;sortedEyeY=eyePosY;sortedEyeZ=eyePosZ;
                }
                long visibility=LodHooks.terrainRevision;
                long frustum=((LodHooks.RenderView) mc.renderGlobal).claritas$viewRevision();
                if (isShadowPass||changed||moved||builtVisibility!=visibility||builtFrustum!=frustum||builtEyeX!=eyePosXTDiv
                        ||builtEyeY!=eyePosYTDiv||builtEyeZ!=eyePosZTDiv||builtCull!=Config.cullFaces||builtIndirect!=Config.indirect) {
                    initIndexBuffers(isShadowPass);++commandBuilds;
                    builtCommands=commandRevision;builtVisibility=visibility;
                    builtFrustum=frustum;
                    builtEyeX=eyePosXTDiv;builtEyeY=eyePosYTDiv;builtEyeZ=eyePosZTDiv;
                    builtCull=Config.cullFaces;builtIndirect=Config.indirect;
                } else ++commandReuses;
                }
            }

            if (isFirstPass && !Compat.keepRenderListLogic() && !Compat.isFalseTweaksModPresent()) {
                updateRenderGlobalStats();
            }

            if(opaquePass && !isShadowPass ) {
                makamys.neodymium.lod.LodManager.prepareNativeMask();
                makamys.neodymium.lod.LodManager.onFrameStart();
                makamys.neodymium.lod.LodManager.render(modelView,projBuf,eyePosX,eyePosY,eyePosZ,
                        eyePosXT,eyePosYT,eyePosZT,(float)terrainYOffset());
            }
            rendered = render(renderPass, alpha);
        }

        isFirstPass = false;
        return rendered;
    }

    private void updateEyePos(double alpha) {
        transformedOrigin.set(0, 0, 0, 1);
        Matrix4f.transform(modelViewMatrixInv, transformedOrigin, transformedOrigin);

        var rve = Minecraft.getMinecraft().renderViewEntity;

        eyePosX = rve.lastTickPosX + (rve.posX - rve.lastTickPosX) * alpha;
        eyePosY = rve.lastTickPosY + (rve.posY - rve.lastTickPosY) * alpha + rve.getEyeHeight();
        eyePosZ = rve.lastTickPosZ + (rve.posZ - rve.lastTickPosZ) * alpha;

        eyePosXT = eyePosX + transformedOrigin.x;
        eyePosYT = eyePosY + transformedOrigin.y;
        eyePosZT = eyePosZ + transformedOrigin.z;

        eyePosXTDiv = Math.floorDiv((int) Math.floor(eyePosXT), 16);
        eyePosYTDiv = Math.floorDiv((int) Math.floor(eyePosYT), 16);
        eyePosZTDiv = Math.floorDiv((int) Math.floor(eyePosZT), 16);
    }

    public void onRenderTickEnd() {
        if (destroyPending) {
            Neodymium.fail("GPU upload failed");
            Minecraft.getMinecraft().renderGlobal.loadRenderers();
            return;
        }
        if(!deferredNativeMeshes.isEmpty()&&System.nanoTime()>=nextManagerAllocationNanos){
            long deadline=System.nanoTime()+500_000L;
            for(int attempts=0;attempts<4&&!deferredNativeMeshes.isEmpty()&&System.nanoTime()<deadline;++attempts){
                Iterator<Mesh> pending=deferredNativeMeshes.iterator();Mesh mesh=pending.next();pending.remove();
                uploadMeshToGPU(mesh);
            }
        }
        if ((gcCounter++ & 3) == 0) {
            long now=System.currentTimeMillis();
            for (GPUMemoryManager mem : mems){mem.runGC(false);mem.trimIdle(now);}
        }
        isFirstPass = true;
    }

    private void sortMeshes(boolean pass0, boolean pass1) {
        for (var mem: mems) {
            for (NeoRegion r : loadedRegionsMap.values()) {
                r.getRenderData(mem).sort(eyePosX, eyePosY, eyePosZ,
                        pass0&&(!Config.optimize||mem.pass==0),pass1&&(!Config.optimize||mem.pass!=0));
            }
        }
    }

    private boolean isRendererVisible(WorldRenderer wr, boolean shadowPass) {
        return shadowPass || (wr.isVisible && makamys.neodymium.lod.LodManager.useNativeColumn(wr.posX>>4,wr.posZ>>4));
    }

    private void initIndexBuffers(boolean shadowPass) {
        if(shadowPass) {renderedMeshesShadow=renderedPolygonsShadow=0;}
        else {renderedMeshesRender=renderedPolygonsRender=0;}
        loadedRegionsList.clear();
        loadedRegionsList.addAll(loadedRegionsMap.values());
        loadedRegionsList.sort(Comparators.REGION_DISTANCE_COMPARATOR.setOrigin(eyePosX, eyePosY, eyePosZ));

        for (var mem: mems) {
            mem.piFirst.clear();
            mem.piCount.clear();
            int order = mem.pass == 0 ? 1 : -1;
            for (int regionI = order == 1 ? 0 : loadedRegionsList.size() - 1; regionI >= 0 && regionI < loadedRegionsList.size(); regionI += order) {
                NeoRegion.RenderData region = loadedRegionsList.get(regionI).getRenderData(mem);
                region.batchFirst = mem.piFirst.position();
                for (Mesh mesh : region.getSentMeshes()) {
                    WorldRenderer wr = ((ChunkMesh) mesh).wr;
                    if ((shadowPass || wr.isInFrustum) && mesh.visible && isRendererVisible(wr, shadowPass) && shouldRenderMesh(mesh)) {
                        if (mem.piFirst.position() >= mem.piFirst.limit() - 16) {
                            mem.growIndexBuffers();
                        }
                        int meshes = mesh.writeToIndexBuffer(mem.piFirst, mem.piCount, eyePosXTDiv, eyePosYTDiv, eyePosZTDiv, mem.pass);
                        if (shadowPass) {
                            renderedMeshesShadow += meshes;
                        } else {
                            renderedMeshesRender += meshes;
                        }
                        for (int j = mem.piCount.position() - meshes; j < mem.piCount.position(); j++) {
                            var count = mem.piCount.get(j) / mem.verticesPerPolygon;
                            if(mem.verticesPerPolygon==4)count*=2;
                            if (shadowPass) {
                                renderedPolygonsShadow += count;
                            } else {
                                renderedPolygonsRender += count;
                            }
                        }
                    }
                    if(Compat.isSpeedupAnimationsEnabled() && !Compat.keepRenderListLogic()) {
                        // Hodgepodge hooks this method to decide what animations to play, make sure it runs
                        wr.getGLCallListForPass(mem.pass);
                    }
                }
                int coalesced=mem.coalesceRange(region.batchFirst);
                if(shadowPass)renderedMeshesShadow-=coalesced;else renderedMeshesRender-=coalesced;
                region.batchLimit = mem.piFirst.position();
            }
            mem.piFirst.flip();
            mem.piCount.flip();
            mem.prepareDrawCommands();
        }
    }

    private boolean shouldRenderMesh(Mesh mesh) {
        // Keep the complete original Far workload, including fully fogged geometry.
        return true;
    }



    private static class DelayedTask implements Comparable<DelayedTask> {
        public final int timestamp;
        public final Runnable task;
        private final int idx;
        private static final AtomicInteger IIDX = new AtomicInteger();
        public DelayedTask(int timestamp, Runnable task) {
            this.timestamp = timestamp;
            this.task = task;
            idx = IIDX.getAndIncrement();
        }
        @Override
        public int compareTo(DelayedTask o) {
            if (timestamp == o.timestamp) {
                return Integer.compare(idx, o.idx);
            }
            return Integer.compare(timestamp, o.timestamp);
        }
    }
    private static int frameCounter = 0;
    private static final TreeSet<DelayedTask> tasks = new TreeSet<>();

    public static void submitTask(Runnable task, int delayFrames) {
        tasks.add(new DelayedTask(frameCounter + delayFrames, task));
    }

    private static void updateRenderGlobalStats() {
        ((LodHooks.RenderView) Minecraft.getMinecraft().renderGlobal).claritas$updateStats();
    }

    private void mainLoop() {
        while (!tasks.isEmpty() && tasks.first().timestamp < frameCounter) tasks.pollFirst().task.run();
        frameCounter++;
        if (Minecraft.getMinecraft().theWorld != null) {
            for (Iterator<Entry<ChunkCoordIntPair, NeoRegion>> it = loadedRegionsMap.entrySet().iterator(); it.hasNext();) {
                NeoRegion region = it.next().getValue();
                if (region.shouldDelete()) { region.destroy(); it.remove(); invalidateCommands(); } else region.tick();
            }
        }
    }


    FloatBuffer modelView = BufferUtils.createFloatBuffer(16);
    FloatBuffer projBuf = BufferUtils.createFloatBuffer(16);
    IntBuffer viewportBuf = BufferUtils.createIntBuffer(16);
    //FloatBuffer projInvBuf = BufferUtils.createFloatBuffer(16);
    FloatBuffer fogColorBuf = BufferUtils.createFloatBuffer(16);
    FloatBuffer fogStartEnd = BufferUtils.createFloatBuffer(2);
    Matrix4f modelViewMatrix = new Matrix4f();
    Matrix4f modelViewMatrixInv = new Matrix4f();
    Matrix4f projMatrix = new Matrix4f();

    private int render(int pass, double alpha) {
        List<GPUMemoryManager> managers = memMap.get(pass);
        if (managers == null) return 0;
        int shader = getShaderProgram(pass);
        if (shader == 0) return 0;
        makamys.neodymium.benchmark.RendererGpuProfiler.Span profile = makamys.neodymium.benchmark.RendererGpuProfiler.begin(
                switch (pass) { case 0 -> "native-pass-0"; case 1 -> "native-pass-1"; case 2 -> "native-pass-2"; default -> "native-pass-3"; });
        boolean fixed = Config.fixedFunction;
        glUseProgram(fixed ? 0 : shader);
        if (!fixed) updateUniforms(alpha, pass);
        ShaderUniforms cached=fixed?null:cachedUniforms(shader);
        int offsetUniform = fixed ? -1 : cached==null?glGetUniformLocation(shader,"renderOffset"):cached.renderOffset, rendered = 0;
        int scaleUniform=fixed?-1:cached==null?glGetUniformLocation(shader,"positionScale"):cached.positionScale;
        com.prupe.mcpatcher.renderpass.RenderPass.enableDisableLightmap(Minecraft.getMinecraft().entityRenderer,alpha);
        for (GPUMemoryManager mem : managers) {
            if(!fixed)glUniform1f(scaleUniform,mem.shortPositions?1f/64f:1f);
            glBindVertexArray(fixed ? mem.fixedVAO : mem.VAO);
            mem.bindDrawCommands();
            int oldLimit = mem.piFirst.limit();
            int order = pass == 0 ? 1 : -1;
            for (int i = order == 1 ? 0 : loadedRegionsList.size()-1; i >= 0 && i < loadedRegionsList.size(); i += order) {
                NeoRegion.RenderData region = loadedRegionsList.get(i).getRenderData(mem);
                if (region.batchLimit == region.batchFirst) continue;
                rendered += region.batchLimit - region.batchFirst;
                Util.setPositionAndLimit(mem.piFirst, region.batchFirst, region.batchLimit);
                Util.setPositionAndLimit(mem.piCount, region.batchFirst, region.batchLimit);
                if (fixed) {
                    glPushMatrix(); glTranslated(region.originX-eyePosX,region.originY-eyePosY+terrainYOffset(),region.originZ-eyePosZ);
                    if(mem.shortPositions)glScalef(1f/64f,1f/64f,1f/64f);
                } else glUniform3f(offsetUniform, (float)(region.originX-eyePosX), (float)(region.originY-eyePosY), (float)(region.originZ-eyePosZ));
                mem.drawRange(region.batchFirst, region.batchLimit);
                if (fixed) glPopMatrix();
            }
            Util.setPositionAndLimit(mem.piFirst, 0, oldLimit);
            Util.setPositionAndLimit(mem.piCount, 0, oldLimit);
            mem.unbindDrawCommands();
        }
        glBindVertexArray(0); glUseProgram(0);
        Minecraft.getMinecraft().entityRenderer.disableLightmap(alpha);
        makamys.neodymium.benchmark.RendererGpuProfiler.end(profile);
        return rendered;
    }

    /** Preserve the base client's fancy-water depth/color replay. */
    public void replayRenderPass(int pass, double alpha) { render(pass, alpha); }

    public Map<String, Object> statistics() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("backend", "neodymium-" + VERSION); out.put("initialized", hasInited);
        out.put("renderedRanges", renderedMeshesRender); out.put("renderedTriangles", renderedPolygonsRender);
        out.put("cpuMeshBytes", ChunkMesh.usedRAM.get()); out.put("regions", loadedRegionsMap.size());
        out.put("nativeFaceMerging",false);
        out.put("terrainYOffset",terrainYOffset());
        out.put("gpuBuffers", mems.size()); out.put("faceCulling", Config.cullFaces);
        out.put("trackedGpuMemory",GpuMemoryLedger.snapshot());
        out.put("deferredGpuUploads",deferredNativeMeshes.size());
        out.put("gpuVertexCapacityBytes",mems.stream().mapToLong(GPUMemoryManager::allocatedVertexBytes).sum());
        out.put("gpuVertexUsedBytes",mems.stream().mapToLong(GPUMemoryManager::liveVertexBytes).sum());
        if(GPUMemoryManager.BENCHMARK_POOL_USAGE){
            List<Map<String,Object>> pools=new java.util.ArrayList<>();
            for(GPUMemoryManager m:mems){
                Map<String,Object> pool=new LinkedHashMap<>();
                pool.put("manager",m.managerIndex);pool.put("pass",m.pass);pool.put("shortPositions",m.shortPositions);
                pool.put("liveBytes",m.liveVertexBytes());pool.put("reservedBytes",m.allocatedVertexBytes());
                pool.put("peakUploadEndBytesIncludingHoles",m.peakUploadedEnd);
                pool.put("peakCapacityAtUploadBytes",m.peakCapacityAtUpload);pools.add(pool);
            }
            out.put("nativeVertexPools",pools);
        }
        out.put("shortPositionBuffers",mems.stream().filter(m->m.shortPositions).count());
        out.put("shortPositionVertexBytes",mems.stream().filter(m->m.shortPositions).mapToLong(GPUMemoryManager::liveVertexBytes).sum());
        out.put("floatPositionVertexBytes",mems.stream().filter(m->!m.shortPositions).mapToLong(GPUMemoryManager::liveVertexBytes).sum());
        out.put("bufferGrowths",mems.stream().mapToLong(m->m.resizes).sum());
        out.put("bufferTrims",mems.stream().mapToLong(m->m.trims).sum());
        out.put("submission", mems.stream().anyMatch(m -> m.usesIndirect()) ? "gpu-indirect" : "cpu-multi-draw");
        out.put("pipeline", Config.fixedFunction ? "fixed" : "shader");
        out.put("commandBuilds",commandBuilds);out.put("commandReuses",commandReuses);
        out.put("optimizations",Config.optimize);
        out.put("emptySectionScansSkipped",LodHooks.emptyRebuildsSkipped);
        out.put("indexedQuadsRequested",Config.indexedQuads);
        out.put("indexedQuads",mems.stream().anyMatch(m->m.verticesPerPolygon==4));
        out.put("indexedQuadsAvailable",indexedTerrain);
        out.put("wideIndices",mems.stream().anyMatch(GPUMemoryManager::usesWideQuadIndices));
        return out;
    }

    private void updateGLValues() {
        glGetFloat(GL_MODELVIEW_MATRIX, modelView);

        glGetFloat(GL_PROJECTION_MATRIX, projBuf);

        glGetInteger(GL_VIEWPORT, viewportBuf);

        projMatrix.load(projBuf);
        projBuf.flip();
        projMatrix.invert();
        //projMatrix.store(projInvBuf);
        //projInvBuf.flip();

        modelViewMatrix.load(modelView);
        modelView.flip();
        modelViewMatrixInv.load(modelViewMatrix).invert();

        fogColorBuf.limit(16);
        glGetFloat(GL_FOG_COLOR, fogColorBuf);
        fogColorBuf.limit(4);

        fogStartEnd.put(glGetFloat(GL_FOG_START));
        fogStartEnd.put(glGetFloat(GL_FOG_END));

        fogStartEnd.flip();

        fogEnabled = GL11.glIsEnabled(GL11.GL_FOG) && !OFUtil.isFogOff();
    }

    private static double terrainYOffset(){
        WorldClient w=Minecraft.getMinecraft().theWorld;
        return w!=null&&w.getWorldInfo().getTerrainType()==WorldType.FLAT?0:.12;
    }
    private void updateUniforms(double alpha, int pass) {
        int program = getShaderProgram(pass);
        ShaderUniforms u=cachedUniforms(program);
        glUniformMatrix4(u==null?glGetUniformLocation(program,"modelView"):u.modelView,false,modelView);
        glUniformMatrix4(u==null?glGetUniformLocation(program,"proj"):u.proj,false,projBuf);
        glUniform4f(u==null?glGetUniformLocation(program,"viewport"):u.viewport,viewportBuf.get(0),viewportBuf.get(1),viewportBuf.get(2),viewportBuf.get(3));
        glUniform4(u==null?glGetUniformLocation(program,"fogColor"):u.fogColor,fogColorBuf);
        glUniform2(u==null?glGetUniformLocation(program,"fogStartEnd"):u.fogStartEnd,fogStartEnd);
        glUniform1i(u==null?glGetUniformLocation(program,"fogMode"):u.fogMode,glGetInteger(GL_FOG_MODE));
        glUniform1f(u==null?glGetUniformLocation(program,"fogDensity"):u.fogDensity,glGetFloat(GL_FOG_DENSITY));
        glUniform1i(u==null?glGetUniformLocation(program,"radialFog"):u.radialFog,GLContext.getCapabilities().GL_NV_fog_distance&&glGetInteger(34138)==34139?1:0);
        double heightBlend=makamys.neodymium.lod.LodManager.isActive()?Math.max(0,Math.min(1,(eyePosY-512)/512)):0;
        glUniform1f(u==null?glGetUniformLocation(program,"horizontalFogBlend"):u.horizontalFogBlend,(float)(heightBlend*heightBlend*(3-2*heightBlend)));
        glUniform1f(u==null?glGetUniformLocation(program,"terrainYOffset"):u.terrainYOffset,(float)terrainYOffset());
        float eyeRadius = WorldCurvature.radiusAtEye(eyePosY);
        glUniform2f(u==null?glGetUniformLocation(program,"curvatureRadius"):u.curvatureRadius,
                eyeRadius, WorldCurvature.surfaceRadius(eyeRadius, eyePosY));
        glUniform1i(u==null?glGetUniformLocation(program,"lightTex"):u.lightTex,1);
        glUniform1i(u==null?glGetUniformLocation(program,"useLightmap"):u.useLightmap,com.prupe.mcpatcher.mal.block.RenderPassAPI.instance.useLightmapThisPass()?1:0);
        glUniform1i(u==null?glGetUniformLocation(program,"atlas"):u.atlas,0);
        modelView.position(0); projBuf.position(0); viewportBuf.position(0); fogColorBuf.position(0); fogStartEnd.position(0);
    }

    /**
     * @implSpec The attributes here need to be kept in sync with {@link makamys.neodymium.renderer.compat.RenderUtil#writeMeshPolygonToBuffer(int[], int, BufferWriter, int, int)}
     */
    public boolean init() {


        attributes = new AttributeSet();

        Neodymium.util.initVertexAttributes(attributes);

        reloadShader();
        return true;
    }

    private GPUMemoryManager initMemoryManager(int pass, int drawMode, int verticesPerPolygon,boolean shortPositions) throws Exception {
        var mem = new GPUMemoryManager(mems.size(), pass, drawMode, verticesPerPolygon,shortPositions);
        mems.add(mem);
        memMap.computeIfAbsent(pass, p -> new ArrayList<>()).add(mem);
        mem.fixedVAO=GL30.glGenVertexArrays();
        bindMemoryManager(mem);
        return mem;
    }
    /** Rebind both layouts after allocation/growth. Existing mesh addresses stay valid. */
    void bindMemoryManager(GPUMemoryManager mem){
        glBindVertexArray(mem.VAO);
        glBindBuffer(GL_ARRAY_BUFFER, mem.VBO);
        if(mem.shortPositions){
            glVertexAttribPointer(0,3,GL_SHORT,false,24,0L);
            glVertexAttribPointer(1,2,GL_FLOAT,false,24,8L);
            glVertexAttribPointer(2,4,GL_UNSIGNED_BYTE,false,24,16L);
            glVertexAttribPointer(3,2,GL_SHORT,false,24,20L);
            for(int i=0;i<4;++i)glEnableVertexAttribArray(i);
        }else Neodymium.util.applyVertexAttributes(attributes);
        // A compatibility pipeline is useful for checking shader parity and for
        // drivers where the programmable path performs worse on tiny polygons.
        glBindVertexArray(mem.fixedVAO);
        int stride=mem.vertexStride;
        glVertexPointer(3,mem.shortPositions?GL_SHORT:GL_FLOAT,stride,0L); glEnableClientState(GL_VERTEX_ARRAY);
        glColorPointer(4,GL_UNSIGNED_BYTE,stride,mem.shortPositions?16L:20L); glEnableClientState(GL_COLOR_ARRAY);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.defaultTexUnit);
        glTexCoordPointer(2,GL_FLOAT,stride,mem.shortPositions?8L:12L); glEnableClientState(GL_TEXTURE_COORD_ARRAY);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.lightmapTexUnit);
        glTexCoordPointer(2,GL_SHORT,stride,mem.shortPositions?20L:24L); glEnableClientState(GL_TEXTURE_COORD_ARRAY);
        OpenGlHelper.setClientActiveTexture(OpenGlHelper.defaultTexUnit);

        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);
    }

    public int getStride() {
        return attributes.stride();
    }

    public void reloadShader(int pass, AttributeSet attributeSet) {
        uniformCache.clear();
        for (int hasFog = 0; hasFog <= 1; hasFog++) {
            Map<String, String> defines = new HashMap<>();
            if (hasFog == 1) {
                defines.put("RENDER_FOG", "");
            }
            if (Config.shortUV) {
                defines.put("SHORT_UV", "");
            }
            if (pass == 0 || pass == 2) defines.put("PASS_0", "");
            attributeSet.addDefines(defines);

            boolean errors = false;

            int vertexShader;
            vertexShader = glCreateShader(GL_VERTEX_SHADER);

            glShaderSource(vertexShader, Preprocessor.preprocess(Util.readFile("shaders/chunk.vert"), defines));
            glCompileShader(vertexShader);

            if (glGetShaderi(vertexShader, GL_COMPILE_STATUS) == 0) {
                System.out.println("Error compiling vertex shader: " + glGetShaderInfoLog(vertexShader, 256));
                errors = true;
            }

            int fragmentShader;
            fragmentShader = glCreateShader(GL_FRAGMENT_SHADER);

            glShaderSource(fragmentShader, Preprocessor.preprocess(Util.readFile("shaders/chunk.frag"), defines));
            glCompileShader(fragmentShader);

            if (glGetShaderi(fragmentShader, GL_COMPILE_STATUS) == 0) {
                System.out.println("Error compiling fragment shader: " + glGetShaderInfoLog(fragmentShader, 256));
                errors = true;
            }

            int newShaderProgram = glCreateProgram();
            glAttachShader(newShaderProgram, vertexShader);
            glAttachShader(newShaderProgram, fragmentShader);
            glLinkProgram(newShaderProgram);

            if (glGetProgrami(newShaderProgram, GL_LINK_STATUS) == 0) {
                System.out.println("Error linking shader: " + glGetShaderInfoLog(newShaderProgram, 256));
                errors = true;
            }

            glDeleteShader(vertexShader); glDeleteShader(fragmentShader);
            if (errors) { glDeleteProgram(newShaderProgram); throw new IllegalStateException("Neodymium shader initialization failed"); }
            ((hasFog == 1) ? shaderProgramsFog : shaderProgramsNoFog)[pass] = newShaderProgram;

        }
    }

    public void reloadShader() {
        for (int pass = 0; pass < 4; ++pass) reloadShader(pass, attributes);
    }

    public void destroy() {
        if (!hasInited) return;
        for (NeoRegion region : loadedRegionsMap.values()) region.destroy();
        for (GPUMemoryManager mem : mems) mem.destroy();
        for (int i=0;i<4;++i) { glDeleteProgram(shaderProgramsFog[i]); glDeleteProgram(shaderProgramsNoFog[i]); }
        loadedRegionsMap.clear(); loadedRegionsList.clear(); memMap.clear(); mems.clear();
        deferredNativeMeshes.clear();
        hasInited = false;
    }

    public void onWorldRendererChanged(WorldRenderer wr, WorldRendererChange change) {
        int x = Math.floorDiv(wr.posX,16), y = Math.floorDiv(wr.posY,16), z = Math.floorDiv(wr.posZ,16);
        if (y < 0 || y >= 16) return;
        NeoRegion region = loadedRegionsMap.get(new ChunkCoordIntPair(Math.floorDiv(x,NeoRegion.SIZE),Math.floorDiv(z,NeoRegion.SIZE)));
        if (region == null) return;
        NeoChunk chunk = region.getChunkAbsolute(x,z);
        chunk.isSectionVisible[y] = change == WorldRendererChange.VISIBLE;
        if (change == WorldRendererChange.DELETED) {
            for (int pass=0;pass<4;++pass) {
                int i=y*4+pass; ChunkMesh mesh=chunk.chunkMeshes[i];
                if (mesh!=null) { removeMesh(mesh); mesh.destroy(); chunk.chunkMeshes[i]=null; --region.meshes; }
            }
        }
        neoChunkChanged(chunk);
    }

    public void onWorldRendererPost(WorldRenderer wr, boolean sort) {
        invalidateCommands();
        int x = Math.floorDiv(wr.posX, 16);
        int y = Math.floorDiv(wr.posY, 16);
        int z = Math.floorDiv(wr.posZ, 16);

        if (Minecraft.getMinecraft().theWorld.getChunkFromChunkCoords(x, z).isChunkLoaded) {
            NeoChunk neoChunk = getNeoChunk(x, z);
            neoChunk.isSectionVisible[y] = ((NeodymiumWorldRenderer) wr).nd$isDrawn();
            neoChunk.putChunkMeshes(y, ((NeodymiumWorldRenderer) wr).nd$getChunkMeshes(), sort);
        }
    }

    public void onRenderFog() {
        forceRenderFog = false;
    }

    private NeoChunk getNeoChunk(int chunkX, int chunkZ) {
        return getRegionContaining(chunkX, chunkZ).getChunkAbsolute(chunkX, chunkZ);
    }

    private NeoRegion getRegionContaining(int chunkX, int chunkZ) {
        int regionX = Math.floorDiv(chunkX, NeoRegion.SIZE);
        int regionZ = Math.floorDiv(chunkZ, NeoRegion.SIZE);
        ChunkCoordIntPair key = new ChunkCoordIntPair(regionX, regionZ);

        NeoRegion region = loadedRegionsMap.get(key);
        if (region == null) {
            region = NeoRegion.load(regionX, regionZ);
            loadedRegionsMap.put(key, region);
        }
        return region;
    }

    public void setVisible(NeoChunk chunk, boolean visible) {
        setVisible(chunk, visible, false);
    }

    public void setVisible(NeoChunk neoChunk, boolean visible, boolean forceCheck) {
        if (!forceCheck && visible == neoChunk.visible) return;

        neoChunk.visible = visible;
        neoChunkChanged(neoChunk);
    }

    public void neoChunkChanged(NeoChunk neoChunk) {
        int newLOD = neoChunk.hasChunkMeshes() ? 2 : 0;
        for (int y = 0; y < 16; y++) {
            for (int pass = 0; pass < 4; pass++) {
                ChunkMesh cm = neoChunk.chunkMeshes[y * 4 + pass];
                if (cm != null) {
                    if (neoChunk.isSectionVisible[y] && newLOD == 2) {
                        if (!cm.visible) {
                            setMeshVisible(cm, true);
                        }
                    } else {
                        if (cm.visible) {
                            setMeshVisible(cm, false);
                        }
                    }
                    uploadMeshToGPU(cm);
                }
            }
        }
    }


    protected void uploadMeshToGPU(Mesh mesh) {
        if (mesh.gpuStatus != GPUStatus.UNSENT || mesh.buffer == null || mesh.verticesPerPolygon == -1) {
            return;
        }
        boolean sent = false;
        GPUMemoryManager mem = null;
        var memArr = memMap.get(mesh.pass);
        if (memArr != null)
            for (int i = 0; i < memArr.size(); i++) {
                mem = memArr.get(i);
                sent = mem.uploadMesh(mesh);
                if (sent)
                    break;
            }
        if (!sent) {
            if(System.nanoTime()<nextManagerAllocationNanos){deferredNativeMeshes.add(mesh);return;}
            try {
                mem = initMemoryManager(mesh.pass, mesh.drawMode, mesh.verticesPerPolygon,mesh.shortPositions);
            } catch (GpuBufferBudget.DeferredAllocation e) {
                nextManagerAllocationNanos=System.nanoTime()+100_000_000L;
                deferredNativeMeshes.add(mesh);return;
            } catch (Exception e) {
                System.err.println("[Neodymium] Could not allocate GPU buffer: " + e.getMessage());
                e.printStackTrace();
                Neodymium.renderer.destroyPending = true;
                return;
            }
            sent=mem.uploadMesh(mesh);
        }
        if(!sent){deferredNativeMeshes.add(mesh);nextManagerAllocationNanos=System.nanoTime()+100_000_000L;return;}
        deferredNativeMeshes.remove(mesh);
        ++LodHooks.terrainRevision;
        NeoRegion region = getRegionContaining(mesh.x, mesh.z);
        region.getRenderData(mem).getSentMeshes().add(mesh);
        mesh.containingRegion = region;
        invalidateCommands();
    }

    protected void setMeshVisible(Mesh mesh, boolean visible) {
        if (mesh == null) return;

        if (mesh.visible != visible) {
            mesh.visible = visible;
            invalidateCommands();
        }
    }

    public void removeMesh(Mesh mesh) {
        deferredNativeMeshes.remove(mesh);
        if (mesh == null) return;
        invalidateCommands();

        var mem = mesh.attachedManager;
        if (mem != null) {
            mesh.attachedManager.deleteMesh(mesh);
            if (mesh.containingRegion != null) {
                mesh.containingRegion.getRenderData(mem).getSentMeshes().remove(mesh);
            }
        }
        setMeshVisible(mesh, false);
    }

    public List<String> getDebugText(boolean statusCommand) {
        List<String> text = new ArrayList<>();
        text.add(
                (!rendererActive ? EnumChatFormatting.RED + "(OFF) " : "")
                        + (statusCommand ? EnumChatFormatting.LIGHT_PURPLE : "")
                        + "Neodymium " + VERSION
        );
        text.addAll(Arrays.asList(
                "Meshes: " + ChunkMesh.instances.get() + " (" + ChunkMesh.usedRAM.get() / 1024 / 1024 + "MB)",
                "Rendered: " + renderedMeshesRender + " (" + renderedPolygonsRender / 1000 + "KQ)"
        ));
        if (Compat.isOptiFineShadersEnabled()) {
            text.add("Shadow Rendered: " + renderedMeshesShadow + " (" + renderedPolygonsShadow / 1000 + "KQ)");
        }
        text.add("VRAM buffers:");
        for (int i = 0; i < mems.size(); i++) {
            var mem = mems.get(i);
            text.addAll(mem.debugText());
        }
        if (makamys.neodymium.lod.LodLoading.turbo()) {
            text.add(EnumChatFormatting.YELLOW + "(!) Renderer speedup active");
        }
        if (hasIncompatibilities) {
            text.add(EnumChatFormatting.YELLOW + "(!) Incompatibilities");
            if (!statusCommand) {
                text.add(EnumChatFormatting.YELLOW + "Type '/neodymium status'");
            }
        }
        return text;
    }

    private int getShaderProgram(int pass) {
        return ((forceRenderFog || isFogEnabled()) ? shaderProgramsFog : shaderProgramsNoFog)[pass];
    }

    private boolean isFogEnabled() {
        switch (Config.renderFog) {
            case TRUE:
                return true;
            case FALSE:
                return false;
            default:
                return fogEnabled;
        }
    }

    private boolean shouldRenderInWorld(World world) {
        return world != null;
    }

    private static boolean isWireframeEnabled() { return false; }

    public static enum WorldRendererChange {
        VISIBLE, INVISIBLE, DELETED
    }
}

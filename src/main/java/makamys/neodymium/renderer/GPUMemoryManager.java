/*
 * Adapted from BTW-Community/Neodymium v0.4.1, commit
 * 600e29a4d1877bec9ca02e9e23970bac42b1fcfc.
 * Copyright (C) 2022 makamys and Neodymium contributors.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Direct BTW base-source integration; see third_party/NEODYMIUM.md.
 */
package makamys.neodymium.renderer;

import makamys.neodymium.Neodymium;
import makamys.neodymium.renderer.Mesh.GPUStatus;
import makamys.neodymium.util.GuiHelper;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBMultiDrawIndirect;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.opengl.GL40;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static makamys.neodymium.config.Config.bufferSizePass0;
import static makamys.neodymium.config.Config.bufferSizePass1;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL31.*;

/** Manages dynamic memory allocation inside a buffer on the GPU. */
public class GPUMemoryManager {
    private static final long MEGABYTE = 1024 * 1024L;
    private static final long[] BUFFER_SIZE_BYTES = {
            bufferSizePass0 * MEGABYTE,
            bufferSizePass1 * MEGABYTE,
            bufferSizePass1 * MEGABYTE,
            bufferSizePass1 * MEGABYTE
    };

    private static final int INDEX_ALLOCATION_SIZE_BYTES = 512 * 4;

    private static final long USED_VRAM_UPDATE_RATE = 1_000_000_000L;

    private static int copyBuffer = GL_ZERO;
    private static long copyBufferSize = 0;

    private final List<Mesh> sentMeshes = new ArrayList<>();

    private long bufferSizeBytes;
    static final boolean BENCHMARK_POOL_USAGE=Boolean.getBoolean("btw.benchmark.auto");
    long peakUploadedEnd,peakCapacityAtUpload;
    private long trackedVertexBytes;
    private final long maxBufferSizeBytes;
    public final boolean shortPositions;
    public final int vertexStride;
    public long resizes,trims;
    private long lastMutation,lastTrimCheck;
    public long allocatedVertexBytes() {return bufferSizeBytes;}
    public long liveVertexBytes() {long n=0;for(Mesh mesh:sentMeshes)n+=mesh.bufferSize();return n;}

    public final int managerIndex;
    public final int pass;
    public final int drawMode;
    public final int verticesPerPolygon;

    private int indexSize;

    private int nextMesh = 0;
    private boolean compactionNeeded;

    private long usedVRAM = 0;
    private long lastUsedVRAMUpdate = 0;

    public int VAO = GL_ZERO;
    public int fixedVAO = GL_ZERO;
    public int VBO = GL_ZERO;

    public IntBuffer piFirst = null;
    public IntBuffer piCount = null;
    private int indirectBuffer;
    private IntBuffer indirectCommands;
    private int quadIndices,quadCapacity;
    private int quadIndexType=GL_UNSIGNED_SHORT;
    public boolean usesWideQuadIndices() {return verticesPerPolygon==4&&quadIndexType==GL_UNSIGNED_INT;}
    private final boolean supportsIndirect = GLContext.getCapabilities().OpenGL43 || GLContext.getCapabilities().GL_ARB_multi_draw_indirect;
    public boolean usesIndirect() { return makamys.neodymium.config.Config.indirect && supportsIndirect; }

    /** GPU command submission avoids the driver's CPU loop over thousands of
     * small normal ranges. Orphan commands so previous frames can finish reading. */
    public void prepareDrawCommands() {
        boolean indexed=verticesPerPolygon==4;
        if(indexed) {
            int max=1;for(int i=0;i<piCount.limit();++i)max=Math.max(max,piCount.get(i)/4);
            ensureQuadIndices(max);
        }
        if (!usesIndirect()) return;
        int words=indexed?5:4,ints=piCount.limit()*words;
        if (indirectCommands == null || indirectCommands.capacity() < ints)
            indirectCommands = BufferUtils.createIntBuffer(Math.max(1024, Integer.highestOneBit(Math.max(1, ints - 1)) << 1));
        indirectCommands.clear();
        for (int i = 0; i < piCount.limit(); ++i) {
            if(indexed)indirectCommands.put(piCount.get(i)/4*6).put(1).put(0).put(piFirst.get(i)).put(0);
            else indirectCommands.put(piCount.get(i)).put(1).put(piFirst.get(i)).put(0);
        }
        indirectCommands.flip();
        if (indirectBuffer == 0) indirectBuffer = glGenBuffers();
        glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, indirectBuffer);
        glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, indirectCommands, GL_STREAM_DRAW);
        glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
    }
    private void ensureQuadIndices(int quads) {
        if(quadCapacity>=quads)return;
        quadCapacity=Math.max(256,Integer.highestOneBit(Math.max(1,quads-1))<<1);
        boolean wide=quadCapacity>16384;
        quadIndexType=wide?GL_UNSIGNED_INT:GL_UNSIGNED_SHORT;
        ByteBuffer indices=BufferUtils.createByteBuffer(quadCapacity*6*(wide?4:2));
        int[] corners={0,1,2,3,0,2};
        for(int i=0;i<quadCapacity;++i) {
            for(int corner:corners) {
                int vertex=i*4+corner;
                if(wide)indices.putInt(vertex);else indices.putShort((short)vertex);
            }
        }
        indices.flip();if(quadIndices==0)quadIndices=glGenBuffers();
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,quadIndices);glBufferData(GL_ELEMENT_ARRAY_BUFFER,indices,GL_STATIC_DRAW);
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,0);
    }
    /** Join only consecutive opaque ranges in the same region/transform, preserving primitive order.
     * Cap at 16-bit local quad indices; never widen indices merely to batch draws. */
    public int coalesceRange(int first) {
        if(!makamys.neodymium.config.Config.lodEnabled || !makamys.neodymium.config.Config.lodOptimize || pass!=0 || verticesPerPolygon!=4)return 0;
        int end=piFirst.position(),write=first;
        for(int read=first;read<end;++read){
            int start=piFirst.get(read),count=piCount.get(read);
            if(write>first && piFirst.get(write-1)+piCount.get(write-1)==start && piCount.get(write-1)+count<=65536){
                piCount.put(write-1,piCount.get(write-1)+count);
            }else{piFirst.put(write,start);piCount.put(write,count);++write;}
        }
        piFirst.position(write);piCount.position(write);return end-write;
    }
    public void bindDrawCommands() {
        if(verticesPerPolygon==4)glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,quadIndices);
        if(usesIndirect())glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER,indirectBuffer);
    }
    public void drawRange(int first, int limit) {
        if(verticesPerPolygon==4) {
            if(usesIndirect())ARBMultiDrawIndirect.glMultiDrawElementsIndirect(drawMode,quadIndexType,first*20L,limit-first,0);
            else for(int i=first;i<limit;++i)org.lwjgl.opengl.GL32.glDrawElementsBaseVertex(drawMode,piCount.get(i)/4*6,quadIndexType,0L,piFirst.get(i));
        }
        else if (usesIndirect()) ARBMultiDrawIndirect.glMultiDrawArraysIndirect(drawMode, first * 16L, limit - first, 0);
        else org.lwjgl.opengl.GL14.glMultiDrawArrays(drawMode, piFirst, piCount);
    }
    public void unbindDrawCommands() {
        if(verticesPerPolygon==4)glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,0);
        if(usesIndirect())glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER,0);
    }

    public GPUMemoryManager(int managerIndex, int pass, int drawMode, int verticesPerPolygon,boolean shortPositions) throws Exception {
        this.maxBufferSizeBytes=BUFFER_SIZE_BYTES[pass];
        this.bufferSizeBytes=makamys.neodymium.config.Config.lodEnabled && makamys.neodymium.config.Config.lodOptimize
                ?Math.min(maxBufferSizeBytes,2*MEGABYTE):maxBufferSizeBytes;
        this.shortPositions=shortPositions;
        this.vertexStride=shortPositions?24:Neodymium.renderer.getStride();

        this.managerIndex = managerIndex;
        this.pass = pass;
        this.drawMode = drawMode;
        this.verticesPerPolygon = verticesPerPolygon;

        try {
            this.VBO = createVBO(bufferSizeBytes);
            trackedVertexBytes=bufferSizeBytes;
            this.VAO = createVAO();
        } catch (Exception e) {
            destroyImpl();
            throw e;
        }

        this.indexSize = INDEX_ALLOCATION_SIZE_BYTES;

        reAllocIndexBuffers();
        piFirst.flip();
        piCount.flip();
    }

    public boolean uploadMesh(Mesh mesh) {
        if(mesh == null || mesh.buffer == null || mesh.verticesPerPolygon != verticesPerPolygon || mesh.shortPositions!=shortPositions)
            return false;

        if(end() + mesh.bufferSize() >= bufferSizeBytes && !growFor(end()+mesh.bufferSize()))
            return false;

        var size = mesh.bufferSize();
        var insertIndex = -1;

        var nextBase = -1L;
        if(!sentMeshes.isEmpty()) {
            if(nextMesh < sentMeshes.size() - 1) {
                var meshA = sentMeshes.get(nextMesh);
                Mesh meshB = null;
                for(var i = nextMesh + 1; i < sentMeshes.size(); i++) {
                    var meshC = sentMeshes.get(i);
                    if(meshC.gpuStatus == Mesh.GPUStatus.SENT) {
                        meshB = meshC;
                        break;
                    }
                }
                if(meshB != null && meshB.offset - meshA.getEnd() >= size) {
                    nextBase = meshA.getEnd();
                    insertIndex = nextMesh + 1;
                }
            }

            if(nextBase == -1)
                nextBase = sentMeshes.get(sentMeshes.size() - 1).getEnd();
        }
        if (nextBase == -1)
            nextBase = 0;

        if (mesh.gpuStatus == GPUStatus.UNSENT) {
            uploadMeshToVBO(mesh, nextBase);
            if(BENCHMARK_POOL_USAGE){
                peakUploadedEnd=Math.max(peakUploadedEnd,nextBase+size);
                peakCapacityAtUpload=Math.max(peakCapacityAtUpload,bufferSizeBytes);
            }

            if (insertIndex == -1) {
                sentMeshes.add(mesh);
            } else {
                sentMeshes.add(insertIndex, mesh);
                nextMesh = insertIndex;
            }
        }

        mesh.gpuStatus = GPUStatus.SENT;
        mesh.attachedManager = this;
        lastMutation=System.currentTimeMillis();
        if(makamys.neodymium.config.Config.optimize&&mesh instanceof ChunkMesh)((ChunkMesh)mesh).discardStagingBuffer();
        return true;
    }

    public void deleteMesh(Mesh mesh) {
        if(mesh == null || mesh.gpuStatus == GPUStatus.UNSENT)
            return;
        mesh.gpuStatus = GPUStatus.PENDING_DELETE;
        mesh.attachedManager = null;
        compactionNeeded=true;
        lastMutation=System.currentTimeMillis();
    }

    public void growIndexBuffers() {
        indexSize *= 1.5F;

        reAllocIndexBuffers();

        piFirst.limit(piFirst.capacity());
        piCount.limit(piCount.capacity());
    }

    public void runGC(boolean full) {
        if(makamys.neodymium.config.Config.optimize&&!compactionNeeded&&!full)return;
        var moved = 0;
        var timesReachedEnd = 0;
        var checksLeft = sentMeshes.size();

        while ((!full && moved < 32 && checksLeft > 0) || full && timesReachedEnd < 2 && !sentMeshes.isEmpty()) {
            checksLeft--;
            nextMesh++;
            if (nextMesh >= sentMeshes.size()) {
                nextMesh = 0;
                timesReachedEnd++;
            }
            var mesh = sentMeshes.get(nextMesh);

            if (mesh.gpuStatus == GPUStatus.SENT) {
                var offset = nextMesh == 0 ? 0 : sentMeshes.get(nextMesh - 1).getEnd();
                if (mesh.offset != offset) {
                    if(!moveMeshInVBO(mesh, offset)){compactionNeeded=true;return;}
                    moved++;
                }
            } else if (mesh.gpuStatus == GPUStatus.PENDING_DELETE) {
                deleteMeshFromVBO(mesh);
                sentMeshes.remove(nextMesh);
                if (nextMesh > 0)
                    nextMesh--;
            }
        }
        if(checksLeft<=0 && moved==0)compactionNeeded=false;
    }

    public List<String> debugText() {
        final long t = System.nanoTime();
        if(t - lastUsedVRAMUpdate > USED_VRAM_UPDATE_RATE) {
            usedVRAM = 0;
            for(Mesh mesh : sentMeshes) {
                usedVRAM += mesh.bufferSize();
            }
            lastUsedVRAMUpdate = t;
        }
        return Collections.singletonList("PASS " + pass + ": " + (usedVRAM / 1024 / 1024) + "MB (" + (end() / 1024 / 1024) + "MB) / " + (bufferSizeBytes / 1024 / 1024) + "MB");
    }

    public int drawDebugInfo(int yOff) {
        int scale = 10000;
        int rowLength = 512;

        int height = (int)(bufferSizeBytes / scale) / rowLength;
        GuiHelper.drawRectangle(0, yOff, rowLength, height, 0x000000, 50);

        int meshI = 0;
        for(Mesh mesh : sentMeshes) {

            int o = (int)(mesh.offset / 10000);
            int o2 = (int)((mesh.offset + mesh.bufferSize()) / 10000);
            if(o / rowLength == o2 / rowLength) {
                if(mesh.gpuStatus != Mesh.GPUStatus.PENDING_DELETE) {
                    GuiHelper.drawRectangle(o % rowLength, o / rowLength + yOff, mesh.bufferSize() / scale + 1, 1, meshI == nextMesh ? 0x00FF00 : 0xFFFFFF);
                }
            } else {
                for(int i = o; i < o2; i++) {
                    int x = i % rowLength;
                    int y = i / rowLength;
                    if(mesh.gpuStatus != Mesh.GPUStatus.PENDING_DELETE) {
                        GuiHelper.drawRectangle(x, y + yOff, 1, 1, 0xFFFFFF);
                    }
                }
            }
            meshI++;
        }
        GuiHelper.drawRectangle(0 % rowLength, 0 + yOff, 4, 4, 0x00FF00);
        GuiHelper.drawRectangle((int)(bufferSizeBytes / scale) % rowLength, (int)(bufferSizeBytes / scale) / rowLength + yOff, 4, 4, 0xFF0000);
        return (int)(bufferSizeBytes / scale) / rowLength + yOff;
    }

    public void destroy() {
        destroyCopyBuffer();
        destroyImpl();
    }

    private void uploadMeshToVBO(Mesh mesh, long offset) {
        mesh.prepareBuffer();
        if (mesh.bufferSize() > 0)
            copyBytesToVBO(offset, mesh.buffer);

        mesh.iFirst = (int) (offset / vertexStride);
        mesh.iCount = mesh.polygonCount * verticesPerPolygon;
        mesh.offset = offset;
    }

    private void deleteMeshFromVBO(Mesh mesh) {
        deleteBytesFromVBO(mesh.offset, mesh.bufferSize());
        mesh.iFirst = -1;
        mesh.offset = -1;
        mesh.visible = false;
        mesh.gpuStatus = GPUStatus.UNSENT;
        mesh.destroyBuffer();
    }

    private void reAllocIndexBuffers() {
        piFirst = refreshIntBuffer(piFirst, BufferUtils.createByteBuffer(indexSize * verticesPerPolygon).asIntBuffer());
        piCount = refreshIntBuffer(piCount, BufferUtils.createByteBuffer(indexSize * verticesPerPolygon).asIntBuffer());
    }

    private boolean moveMeshInVBO(Mesh mesh, long newOffset) {
        if(!moveBytesInVBO(mesh.offset, newOffset, mesh.bufferSize()))return false;
        mesh.iFirst = (int) (newOffset / vertexStride);
        mesh.offset = newOffset;
        Neodymium.renderer.invalidateCommands();
        return true;
    }

    private void copyBytesToVBO(long offset, ByteBuffer bytes) {
        if (bytes.remaining() == 0)
            return;

        glBindBuffer(GL_ARRAY_BUFFER, VBO);
        glBufferSubData(GL_ARRAY_BUFFER, offset, bytes);
        glBindBuffer(GL_ARRAY_BUFFER, GL_ZERO);
    }
    
    private boolean moveBytesInVBO(long sourceOffsetBytes, long targetOffsetBytes, long sizeBytes) {
        if (sizeBytes == 0)
            return true;

        var targetEndBytes = targetOffsetBytes + sizeBytes;
        var sourceEndBytes = sourceOffsetBytes + sizeBytes;

        glBindBuffer(GL_ARRAY_BUFFER, VBO);
        if (sourceOffsetBytes <= targetEndBytes && sourceEndBytes >= targetOffsetBytes) {
            if(!prepareCopyBuffer(sizeBytes)){glBindBuffer(GL_ARRAY_BUFFER,GL_ZERO);return false;}
                    
            glBindBuffer(GL_COPY_WRITE_BUFFER, copyBuffer);
            
            glCopyBufferSubData(GL_ARRAY_BUFFER, GL_COPY_WRITE_BUFFER, sourceOffsetBytes, 0, sizeBytes);
            glCopyBufferSubData(GL_COPY_WRITE_BUFFER, GL_ARRAY_BUFFER, 0, targetOffsetBytes, sizeBytes);
            glBindBuffer(GL_COPY_WRITE_BUFFER, GL_ZERO);
        } else {
            glCopyBufferSubData(GL_ARRAY_BUFFER, GL_ARRAY_BUFFER, sourceOffsetBytes, targetOffsetBytes, sizeBytes);
        }
        glBindBuffer(GL_ARRAY_BUFFER, GL_ZERO);
        return true;
    }

    private void deleteBytesFromVBO(long offsetBytes, long sizeBytes) {
        // NO-OP
    }

    private long end() {
        return sentMeshes.isEmpty() ? 0 : sentMeshes.get(sentMeshes.size() - 1).getEnd();
    }

    private void destroyImpl() {
        if(quadIndices!=0) {glDeleteBuffers(quadIndices);quadIndices=0;quadCapacity=0;}
        if (fixedVAO != GL_ZERO) { glDeleteVertexArrays(fixedVAO); fixedVAO = GL_ZERO; }
        if (indirectBuffer != 0) { glDeleteBuffers(indirectBuffer); indirectBuffer = 0; }
        if (VAO != GL_ZERO) {
            glDeleteVertexArrays(VAO);
            VAO = GL_ZERO;
        }
        if (VBO != GL_ZERO) {
            GpuBufferBudget.retire(GpuMemoryLedger.Kind.NATIVE_VERTEX,VBO,trackedVertexBytes);
            VBO = GL_ZERO;
            trackedVertexBytes=0;
        }
    }

    private boolean growFor(long needed){
        if(!(makamys.neodymium.config.Config.lodEnabled && makamys.neodymium.config.Config.lodOptimize) || needed>=maxBufferSizeBytes)return false;
        long quantum=16*MEGABYTE;
        long target=Math.min(maxBufferSizeBytes,((needed+Math.max(8*MEGABYTE,needed/4)+quantum-1)/quantum)*quantum);
        if(resizeVbo(target)){++resizes;return true;}return false;
    }
    /** Reclaim unused format capacity after travel without churning active buffers. */
    public void trimIdle(long now){
        if(!(makamys.neodymium.config.Config.lodEnabled && makamys.neodymium.config.Config.lodOptimize)
                || now-lastMutation<2000 || now-lastTrimCheck<3000)return;
        lastTrimCheck=now;
        long quantum=16*MEGABYTE,liveEnd=end();
        long target=Math.max(32*MEGABYTE,((liveEnd+liveEnd/4+quantum-1)/quantum)*quantum);
        if(target<=bufferSizeBytes*3/4 && resizeVbo(target))++trims;
    }
    private boolean resizeVbo(long target){
        int next=0;
        try{
            next=GpuBufferBudget.create(GpuMemoryLedger.Kind.NATIVE_VERTEX,GL_ARRAY_BUFFER,target,GL_STATIC_DRAW);
            if(next==0)return false;
            glBindBuffer(GL_COPY_READ_BUFFER,VBO);glBindBuffer(GL_COPY_WRITE_BUFFER,next);
            long copyBytes=end(),copyStart=System.nanoTime();
            if(copyBytes>0)glCopyBufferSubData(GL_COPY_READ_BUFFER,GL_COPY_WRITE_BUFFER,0,0,copyBytes);
            GpuMemoryLedger.copied(copyBytes,System.nanoTime()-copyStart);
            glBindBuffer(GL_COPY_READ_BUFFER,0);glBindBuffer(GL_COPY_WRITE_BUFFER,0);
            if(!GpuBufferBudget.copySucceeded())return false;
            GpuBufferBudget.retire(GpuMemoryLedger.Kind.NATIVE_VERTEX,VBO,trackedVertexBytes);
            VBO=next;next=0;bufferSizeBytes=target;trackedVertexBytes=target;
            Neodymium.renderer.bindMemoryManager(this);
            return true;
        }catch(Exception e){System.err.println("[Neodymium] Native buffer resize failed: "+e.getMessage());return false;}
        finally{if(next!=0)GpuBufferBudget.retire(GpuMemoryLedger.Kind.NATIVE_VERTEX,next,target);glBindBuffer(GL_ARRAY_BUFFER,GL_ZERO);}
    }
    private static int createVBO(long sizeBytes) throws Exception {
        // AMD's dynamic allocation can reside in shared system memory. Static
        // describes repeated GPU reads; subrange updates/copies remain legal.
        int vbo=GpuBufferBudget.create(GpuMemoryLedger.Kind.NATIVE_VERTEX,GL_ARRAY_BUFFER,sizeBytes,GL_STATIC_DRAW);
        glBindBuffer(GL_ARRAY_BUFFER, GL_ZERO);
        if(vbo==0)throw new GpuBufferBudget.DeferredAllocation(sizeBytes);
        return vbo;
    }

    private static int createVAO() throws Exception {
        var vao = glGenVertexArrays();
        if (vao == GL_ZERO)
            throw new Exception("Failed to create vertex array");
        return vao;
    }

    private static void flushGLError() {
        while (glGetError() != GL_NO_ERROR) ;
    }

    private static boolean checkGLError() {
        return glGetError() != GL_NO_ERROR;
    }

    private static IntBuffer refreshIntBuffer(IntBuffer oldBuf, IntBuffer newBuf) {
        // Preserve the already-written draw commands during a capacity increase.
        if (oldBuf != null) {
            int position = oldBuf.position();
            oldBuf.position(0).limit(position);
            newBuf.put(oldBuf);
        }
        return newBuf;
    }

    private static boolean prepareCopyBuffer(long requiredSizeBytes) {
        if (copyBufferSize >= requiredSizeBytes)
            return true;
        long target=next16Megabyte(requiredSizeBytes);
        int next=GpuBufferBudget.create(GpuMemoryLedger.Kind.NATIVE_COPY,GL_COPY_WRITE_BUFFER,target,GL_DYNAMIC_COPY);
        if(next==0)return false;
        GpuBufferBudget.retire(GpuMemoryLedger.Kind.NATIVE_COPY,copyBuffer,copyBufferSize);
        copyBuffer=next;copyBufferSize=target;
        glBindBuffer(GL_COPY_WRITE_BUFFER, GL_ZERO);
        return true;
    }

    private static void destroyCopyBuffer() {
        if (copyBuffer == GL_ZERO)
            return;

        GpuBufferBudget.retire(GpuMemoryLedger.Kind.NATIVE_COPY,copyBuffer,copyBufferSize);
        copyBuffer = GL_ZERO;
        copyBufferSize = 0;
    }

    private static long next16Megabyte(long size) {
        var sixteenMegs = 16 * MEGABYTE;
        var increments = size / sixteenMegs + 1;
        return increments * sixteenMegs;
    }
}

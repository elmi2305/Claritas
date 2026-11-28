package makamys.neodymium.lod;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import makamys.neodymium.config.Config;
import makamys.neodymium.renderer.GpuBufferBudget;
import makamys.neodymium.renderer.GpuMemoryLedger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.opengl.GLSync;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL32.*;
import static org.lwjgl.opengl.GL42.*;
import static org.lwjgl.opengl.GL43.*;
import static org.lwjgl.opengl.ARBBufferStorage.*;

/** Bounded, nonblocking GL-thread noise batches. Workers submit immutable seed/biome inputs. */
public final class LodGpuNoise {
    public static final boolean ENABLED=Boolean.parseBoolean(System.getProperty("neodymium.lod.gpuNoise","true"));
    private static final int MAX_COLUMNS=512, INPUT_COLUMN_BYTES=4*Integer.BYTES, MODEL_BYTES=LodNoiseModel.OCTAVES*LodNoiseModel.OCTAVE_BYTES;
    private static final int INPUT_BYTES=MAX_COLUMNS*INPUT_COLUMN_BYTES, OUTPUT_VALUES=MAX_COLUMNS*52;
    private static final int OUTPUT_BYTES=OUTPUT_VALUES*Double.BYTES;
    private static final RuntimeException CANCELLED=new IllegalStateException("GPU noise epoch retired");
    private static final RuntimeException CPU_ONLY=new IllegalStateException("CPU terrain noise selected");
    interface Completion {
        void accept(ReadbackBatch batch, int offset, Throwable error);
    }
    private record Request(int epoch,LodSparseTerrain terrain,Completion completion){}
    private static final ConcurrentLinkedQueue<Request> pending=new ConcurrentLinkedQueue<>();
    private static final Slot[] slots={new Slot(),new Slot(),new Slot()};
    private static final ReadbackPool readbacks=new ReadbackPool(slots.length*4, OUTPUT_VALUES);
    private static volatile boolean failed;
    private static volatile String status=ENABLED?"awaiting-work":"disabled";
    private static int epoch,program,countUniform,modelBuffer;
    private static boolean persistent;
    private static long submitted,completed,columns,maxPumpNanos,readbackNanos,dispatches,cancelled,compileNanos,maxReadbackNanos,maxDispatchNanos;
    private static long readbackCopies,readbackDeferrals;

    private static final class Slot {
        int input,output,usedColumns;
        final ByteBuffer upload=BufferUtils.createByteBuffer(INPUT_BYTES),readback=BufferUtils.createByteBuffer(OUTPUT_BYTES);
        final DoubleBuffer readbackValues=readback.order(ByteOrder.nativeOrder()).asDoubleBuffer();
        final ArrayDeque<Request> requests=new ArrayDeque<>();
        GLSync fence;
        DoubleBuffer mappedValues;
    }

    /** The GL thread publishes a batch and workers own its disjoint slices until reduction completes. */
    static final class ReadbackBatch {
        final double[] values;
        private final AtomicInteger readers=new AtomicInteger();

        ReadbackBatch(int length){values=new double[length];}
        void retain(){readers.incrementAndGet();}
        void release(){readers.decrementAndGet();}
    }

    /** Only the GL thread borrows. If all batches are leased, a completed GPU slot can wait. */
    static final class ReadbackPool {
        private final ReadbackBatch[] batches;
        private final int length;
        private int created;

        ReadbackPool(int capacity, int length){
            batches=new ReadbackBatch[capacity];
            this.length=length;
        }

        ReadbackBatch tryBorrow(){
            for(int i=0;i<created;++i){
                ReadbackBatch batch=batches[i];
                if(batch.readers.get()==0){batch.retain();return batch;}
            }
            if(created==batches.length)return null;
            ReadbackBatch batch=new ReadbackBatch(length);
            batch.retain();
            batches[created++]=batch;
            return batch;
        }
    }

    public static boolean available(){return ENABLED&&!failed&&Config.lodGpuWork!=0;}
    static boolean failed(){return failed;}
    static int batchColumns(){return Config.lodGpuWork==0?0:highWork()?MAX_COLUMNS:128;}
    private static boolean highWork(){return Config.lodGpuWork==2||LodLoading.turbo();}
    /** Compile once during ordinary client startup, before an interactive world needs density work. */
    public static void prepare(){
        if(!available()||program!=0)return;
        try{initialize();}catch(Throwable error){reject("kernel initialization: "+error);}
    }
    public static void reject(String reason){failed=true;status="cpu-fallback: "+reason;System.err.println("[Claritas GPU noise] "+status);}
    static void submit(int requestEpoch,LodSparseTerrain terrain,Completion completion){
        // The caller owns one of LodGenerator's bounded sparse admission tickets.
        // A successful completion owns one batch reference until its worker finishes.
        pending.add(new Request(requestEpoch,terrain,completion));
    }
    public static Map<String,Object> snapshot(){
        Map<String,Object> out=new LinkedHashMap<>();out.put("status",ENABLED&&Config.lodGpuWork==0?"cpu-only":status);out.put("workPolicy",Config.lodGpuWork);out.put("submitted",submitted);out.put("completed",completed);
        out.put("columns",columns);out.put("dispatches",dispatches);out.put("pending",pending.size());out.put("cancelled",cancelled);
        out.put("maxPumpMicros",maxPumpNanos/1000d);out.put("readbackMicros",readbackNanos/1000d);
        out.put("compileMicros",compileNanos/1000d);out.put("maxReadbackMicros",maxReadbackNanos/1000d);out.put("maxDispatchMicros",maxDispatchNanos/1000d);
        out.put("readbackBatchesAllocated",readbacks.created);out.put("readbackBatchCopies",readbackCopies);
        out.put("readbackDeferrals",readbackDeferrals);out.put("readbackPoolCapacity",readbacks.batches.length);
        out.put("readbackPolicy",persistent?"fenced-persistent-map":"fenced-buffer-read");
        out.put("uploadPolicy","fenced-buffer-upload");
        out.put("inputBytesPerColumn",INPUT_COLUMN_BYTES);
        out.put("maxBatchColumns",batchColumns());out.put("storageBatchColumns",MAX_COLUMNS);out.put("maxInFlightBatches",slots.length);return out;
    }
    /** Client GL thread only. No glFinish, nonzero fence waits or reads of unfinished output. */
    public static long pump(){return pump(false);}

    static long pump(boolean betweenFrames){
        if(!ENABLED)return 0;
        int maxColumns=batchColumns();
        if(maxColumns==0)drain(CPU_ONLY);
        int inFlight = 0;
        for (Slot slot : slots) if (slot.fence != null) ++inFlight;
        boolean hasInput = !pending.isEmpty();
        if (inFlight == 0 && !hasInput && (!failed || modelBuffer == 0)) return 0;
        if(!GLContext.getCapabilities().OpenGL43){reject("OpenGL 4.3 unavailable");drain(new IllegalStateException(status));return 0;}
        long begin=System.nanoTime();State state=null;
        try {
            if(failed)throw new IllegalStateException(status);
            if(program==0)initialize();
            for(Slot slot:slots)if(slot.fence!=null){
                int result=glClientWaitSync(slot.fence,0,0);
                if(result==GL_WAIT_FAILED)throw new IllegalStateException("Noise completion fence failed");
                if(result!=GL_ALREADY_SIGNALED&&result!=GL_CONDITION_SATISFIED)continue;
                ReadbackBatch batch=readbacks.tryBorrow();
                if(batch==null){++readbackDeferrals;continue;}
                try{
                    glDeleteSync(slot.fence);slot.fence=null;
                    if(slot.mappedValues==null&&state==null)state=new State();
                    readback(slot,batch);
                }finally{batch.release();}
            }
            int dispatched=0,limit=maxColumns==MAX_COLUMNS?slots.length:1;
            if(maxColumns!=0){
                for(Slot slot:slots)if(slot.fence==null&&!pending.isEmpty()){
                    if(state==null)state=new State();
                    fill(slot,maxColumns);if(slot.usedColumns!=0){dispatch(slot);if(++dispatched>=limit)break;}
                }
            }
            // The display swap will not flush commands until the next presented frame.
            if(betweenFrames&&dispatched>0)glFlush();
        }catch(Throwable error){
            if(!failed){failed=true;status="cpu-fallback: "+error;System.err.println("[Claritas GPU noise] "+status);}
            release();drain(error);
        }finally{
            if(state!=null)state.restore();
            maxPumpNanos=Math.max(maxPumpNanos,System.nanoTime()-begin);
        }
        return System.nanoTime()-begin;
    }

    private static void readback(Slot slot, ReadbackBatch batch){
        long begin=System.nanoTime();
        int length=slot.usedColumns*52;
        DoubleBuffer source=slot.mappedValues!=null?slot.mappedValues:slot.readbackValues;
        source.clear().limit(length);
        if(slot.mappedValues==null){
            slot.readback.clear().limit(length*Double.BYTES);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER,slot.output);
            glGetBufferSubData(GL_SHADER_STORAGE_BUFFER,0,slot.readback);
        }
        source.get(batch.values,0,length);
        ++readbackCopies;
        int offset=0;
        Request request;
        while((request=slot.requests.pollFirst())!=null){
            if(request.epoch==epoch){
                batch.retain();
                try{request.completion.accept(batch,offset,null);}
                catch(RuntimeException | Error error){batch.release();throw error;}
                ++completed;
            }else{
                ++cancelled;
                request.completion.accept(null,0,CANCELLED);
            }
            offset+=request.terrain.columns*52;
        }
        long elapsed=System.nanoTime()-begin;
        readbackNanos+=elapsed;
        maxReadbackNanos=Math.max(maxReadbackNanos,elapsed);
    }
    private static void initialize()throws Exception{
        long begin=System.nanoTime();
        if(!GLContext.getCapabilities().OpenGL43)throw new IllegalStateException("OpenGL 4.3 unavailable");
        String source;
        try(InputStream input=LodGpuNoise.class.getResourceAsStream("/assets/neodymium/shaders/lod_noise.comp")){
            if(input==null)throw new IllegalStateException("Missing noise kernel");source=new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
        int shader=glCreateShader(GL_COMPUTE_SHADER),created=0;
        try {
            glShaderSource(shader,source);glCompileShader(shader);
            if(glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE)throw new IllegalStateException(glGetShaderInfoLog(shader,16384));
            created=glCreateProgram();glAttachShader(created,shader);glLinkProgram(created);
            if(glGetProgrami(created,GL_LINK_STATUS)==GL_FALSE)throw new IllegalStateException(glGetProgramInfoLog(created,16384));
            program=created;created=0;countUniform=glGetUniformLocation(program,"columnCount");status="active";
            persistent=GLContext.getCapabilities().OpenGL44||GLContext.getCapabilities().GL_ARB_buffer_storage;
            compileNanos=System.nanoTime()-begin;
        }finally {glDeleteShader(shader);if(created!=0)glDeleteProgram(created);}
    }
    private static int allocate(int bytes){
        int buffer=GpuBufferBudget.create(GpuMemoryLedger.Kind.LOD_COMPUTE,GL_SHADER_STORAGE_BUFFER,bytes,GL_STREAM_DRAW);
        if(buffer==0)throw new IllegalStateException("Compute storage admission deferred");return buffer;
    }
    private static void fill(Slot slot,int maxColumns){
        slot.usedColumns=0;slot.upload.clear();
        Request request;
        while((request=pending.peek())!=null){
            if(request.epoch!=epoch){pending.poll();++cancelled;request.completion.accept(null,0,CANCELLED);continue;}
            if(slot.usedColumns+request.terrain.columns>maxColumns)break;
            pending.poll();slot.requests.add(request);LodSparseTerrain terrain=request.terrain;
            if(modelBuffer==0){modelBuffer=allocate(MODEL_BYTES);glBufferSubData(GL_SHADER_STORAGE_BUFFER,0,terrain.model.packed.duplicate());}
            for(int col=0;col<terrain.columns;++col)
                slot.upload.putInt(terrain.originX[col]).putInt(terrain.originZ[col]).putInt(terrain.localX[col]).putInt(terrain.localZ[col]);
            slot.usedColumns+=terrain.columns;++submitted;
        }
        slot.upload.flip();
    }
    private static void dispatch(Slot slot){
        long begin=System.nanoTime();
        if(slot.input==0)slot.input=allocate(INPUT_BYTES);
        if(slot.output==0){
            if(persistent){
                int flags=GL_MAP_READ_BIT|GL_MAP_PERSISTENT_BIT|GL_MAP_COHERENT_BIT;
                slot.output=GpuBufferBudget.createStorage(GpuMemoryLedger.Kind.LOD_COMPUTE,GL_SHADER_STORAGE_BUFFER,OUTPUT_BYTES,flags);
                if(slot.output==0)throw new IllegalStateException("Mapped compute storage admission deferred");
                ByteBuffer mapped=glMapBufferRange(GL_SHADER_STORAGE_BUFFER,0,OUTPUT_BYTES,flags,null);
                if(mapped==null)throw new IllegalStateException("Compute output mapping failed");
                slot.mappedValues=mapped.order(ByteOrder.nativeOrder()).asDoubleBuffer();
            }else{
                slot.output=GpuBufferBudget.create(GpuMemoryLedger.Kind.LOD_COMPUTE,GL_SHADER_STORAGE_BUFFER,OUTPUT_BYTES,GL_STREAM_READ);
                if(slot.output==0)throw new IllegalStateException("Compute output admission deferred");
            }
        }
        glBindBuffer(GL_SHADER_STORAGE_BUFFER,slot.input);glBufferSubData(GL_SHADER_STORAGE_BUFFER,0,slot.upload);
        glUseProgram(program);glUniform1i(countUniform,slot.usedColumns);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,modelBuffer);glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,slot.input);glBindBufferBase(GL_SHADER_STORAGE_BUFFER,2,slot.output);
        glDispatchCompute((slot.usedColumns+63)/64,4,1);
        glMemoryBarrier(persistent?GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT:GL_BUFFER_UPDATE_BARRIER_BIT);
        slot.fence=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);
        if(slot.fence==null)throw new IllegalStateException("Noise fence unavailable");
        columns+=slot.usedColumns;++dispatches;
        maxDispatchNanos=Math.max(maxDispatchNanos,System.nanoTime()-begin);
    }
    /** GL-thread world transition. Old worker callbacks must still release their admission ticket. */
    public static void reset(int newEpoch){
        if(!ENABLED)return;
        epoch=newEpoch;
        if(!GLContext.getCapabilities().OpenGL43){failed=true;status="cpu-fallback: OpenGL 4.3 unavailable";drain(CANCELLED);return;}
        State state=new State();
        try{release();drain(CANCELLED);}finally{state.restore();}
    }
    private static void drain(Throwable error){Request request;while((request=pending.poll())!=null){++cancelled;request.completion.accept(null,0,error);}}
    private static void release(){
        for(Slot slot:slots){
            if(slot.fence!=null){glDeleteSync(slot.fence);slot.fence=null;}
            GpuBufferBudget.retire(GpuMemoryLedger.Kind.LOD_COMPUTE,slot.input,INPUT_BYTES);
            GpuBufferBudget.retire(GpuMemoryLedger.Kind.LOD_COMPUTE,slot.output,OUTPUT_BYTES);slot.input=slot.output=0;slot.mappedValues=null;
            Request request;
            while((request=slot.requests.pollFirst())!=null){++cancelled;request.completion.accept(null,0,CANCELLED);}
        }
        GpuBufferBudget.retire(GpuMemoryLedger.Kind.LOD_COMPUTE,modelBuffer,MODEL_BYTES);modelBuffer=0;
    }
    private static final class State {
        final int oldProgram=glGetInteger(GL_CURRENT_PROGRAM),generic=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        final int[] buffer=new int[3];final long[] start=new long[3],size=new long[3];
        State(){for(int i=0;i<3;++i){buffer[i]=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING,i);start[i]=glGetInteger64(GL_SHADER_STORAGE_BUFFER_START,i);size[i]=glGetInteger64(GL_SHADER_STORAGE_BUFFER_SIZE,i);}}
        void restore(){
            glUseProgram(oldProgram);
            for(int i=0;i<3;++i)if(buffer[i]!=0&&size[i]>0)glBindBufferRange(GL_SHADER_STORAGE_BUFFER,i,buffer[i],start[i],size[i]);else glBindBufferBase(GL_SHADER_STORAGE_BUFFER,i,buffer[i]);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER,generic);
        }
    }
    private LodGpuNoise(){}
}

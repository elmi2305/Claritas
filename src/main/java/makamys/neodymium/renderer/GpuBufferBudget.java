package makamys.neodymium.renderer;

import java.util.ArrayDeque;
import java.util.Iterator;
import org.lwjgl.opengl.GLSync;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL32.*;

/** GL-thread storage admission and nonblocking retirement of replaced buffers. */
public final class GpuBufferBudget {
    public static final class DeferredAllocation extends Exception {
        public DeferredAllocation(long bytes){super("GPU storage admission deferred for "+bytes+" bytes");}
    }
    private static final class Retired {
        final GpuMemoryLedger.Kind kind;final long bytes;final GLSync fence;
        Retired(GpuMemoryLedger.Kind kind,long bytes,GLSync fence){this.kind=kind;this.bytes=bytes;this.fence=fence;}
    }
    private static final ArrayDeque<Retired> retired=new ArrayDeque<>();
    public static int create(GpuMemoryLedger.Kind kind,int binding,long bytes,int usage){
        return create(kind,binding,bytes,usage,false);
    }
    /** Requires ARB_buffer_storage; retains the same admission and in-flight retirement accounting. */
    public static int createStorage(GpuMemoryLedger.Kind kind,int binding,long bytes,int flags){
        return create(kind,binding,bytes,flags,true);
    }
    private static int create(GpuMemoryLedger.Kind kind,int binding,long bytes,int usage,boolean immutable){
        poll();
        if(!GpuMemoryLedger.reserve(kind,bytes))return 0;
        int buffer=0;
        try {
            // Preserve visibility of earlier GL failures instead of attributing
            // them to the allocation or silently clearing diagnostics.
            for(int i=0;i<8;++i){int error=glGetError();if(error==GL_NO_ERROR)break;System.err.println("[Renderer GPU] Earlier GL error "+Integer.toHexString(error));}
            buffer=glGenBuffers();
            if(buffer==0)throw new IllegalStateException("No buffer object");
            glBindBuffer(binding,buffer);
            if(immutable)org.lwjgl.opengl.ARBBufferStorage.glBufferStorage(binding,bytes,usage);
            else glBufferData(binding,bytes,usage);
            int error=glGetError();
            if(error!=GL_NO_ERROR)throw new IllegalStateException("Storage allocation GL error "+Integer.toHexString(error));
            return buffer;
        } catch(RuntimeException error) {
            if(buffer!=0)glDeleteBuffers(buffer);
            GpuMemoryLedger.change(kind,-bytes);
            System.err.println("[Renderer GPU] Allocation deferred: "+error.getMessage());return 0;
        }
    }
    public static boolean copySucceeded(){
        int error=glGetError();
        if(error==GL_NO_ERROR)return true;
        System.err.println("[Renderer GPU] Copy rejected with GL error "+Integer.toHexString(error));return false;
    }
    public static void retire(GpuMemoryLedger.Kind kind,int buffer,long bytes){
        if(buffer==0)return;
        if(bytes<=0){glDeleteBuffers(buffer);return;}
        GLSync fence;
        try {
            fence=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);
            if(fence==null)throw new IllegalStateException("No retirement fence");
        }catch(RuntimeException error){
            // Allocation pressure must not lose ownership/accounting merely
            // because the driver could not create another synchronization object.
            System.err.println("[Renderer GPU] Retirement fence unavailable; finishing queued GPU work");
            glFinish();glDeleteBuffers(buffer);GpuMemoryLedger.change(kind,-bytes);return;
        }
        glDeleteBuffers(buffer);
        GpuMemoryLedger.retiring(bytes);
        retired.addLast(new Retired(kind,bytes,fence));
    }
    public static void poll(){
        for(Iterator<Retired> it=retired.iterator();it.hasNext();){
            Retired old=it.next();int state=glClientWaitSync(old.fence,0,0L);
            if(state==GL_WAIT_FAILED){
                // Only an actual synchronization failure takes a blocking path.
                System.err.println("[Renderer GPU] Retirement fence failed; finishing queued GPU work");glFinish();
            }else if(state!=GL_ALREADY_SIGNALED&&state!=GL_CONDITION_SATISFIED)continue;
            glDeleteSync(old.fence);GpuMemoryLedger.retired(old.kind,old.bytes);it.remove();
        }
    }
    private GpuBufferBudget(){}
}

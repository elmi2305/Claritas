package makamys.neodymium.benchmark;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GLContext;

/** Optional asynchronous diagnostic. Disabled for comparative throughput runs;
 * never waits for GPU completion, including when the pending queue fills. */
public final class RendererGpuProfiler {
    private static final boolean ENABLED = Boolean.getBoolean("btw.renderer.profile");
    private static final ArrayDeque<Span> pending = new ArrayDeque<>(), spare = new ArrayDeque<>();
    private static final Map<String, double[]> averages = new LinkedHashMap<>();
    public static final class Span { int start,end; long cpu; String phase; }
    public static Span begin(String phase) {
        if (!ENABLED || !GLContext.getCapabilities().OpenGL33 || pending.size()>=128) return null;
        Span span=spare.pollFirst();
        if (span==null) {span=new Span();span.start=GL15.glGenQueries();span.end=GL15.glGenQueries();}
        span.phase=phase;span.cpu=System.nanoTime();GL33.glQueryCounter(span.start,GL33.GL_TIMESTAMP);return span;
    }
    public static void end(Span span) {
        if(span==null)return;
        GL33.glQueryCounter(span.end,GL33.GL_TIMESTAMP);span.cpu=System.nanoTime()-span.cpu;pending.addLast(span);
    }
    public static void poll() {
        if(!ENABLED)return;
        while(!pending.isEmpty()&&GL15.glGetQueryObjecti(pending.peekFirst().end,GL15.GL_QUERY_RESULT_AVAILABLE)!=0) {
            Span span=pending.removeFirst();
            double gpu=(GL33.glGetQueryObjectui64(span.end,GL15.GL_QUERY_RESULT)-GL33.glGetQueryObjectui64(span.start,GL15.GL_QUERY_RESULT))/1e6;
            double[] value=averages.computeIfAbsent(span.phase,k->new double[3]);
            double weight=value[2]==0?1:.02;value[0]+=(gpu-value[0])*weight;value[1]+=(span.cpu/1e6-value[1])*weight;++value[2];
            spare.addLast(span);
        }
    }
    public static Map<String,Object> statistics() {
        Map<String,Object> result=new LinkedHashMap<>();result.put("enabled",ENABLED);
        averages.forEach((phase,v)->result.put(phase,java.util.Arrays.asList(v[0],v[1],v[2])));
        result.put("units","rolling GPU ms, CPU submission ms, diagnostic samples; asynchronous, not presentation latency");return result;
    }
    private RendererGpuProfiler() {}
}

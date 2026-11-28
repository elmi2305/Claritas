package makamys.neodymium.lod;

import java.lang.management.ManagementFactory;
import java.lang.reflect.*;
import java.nio.*;
import java.util.*;

/** Verify actual mesh finalization, independent face order, ownership and allocated bytes. */
public class LodMesherBufferCheck {
    static final float[][][] FACE={
        {{0,0,0},{0,0,1},{1,0,1},{1,0,0}},{{0,0,0},{0,0,1},{0,1,1},{0,1,0}},
        {{0,0,0},{0,1,0},{0,1,1},{0,0,1}},{{0,0,0},{0,1,0},{1,1,0},{1,0,0}},
        {{0,0,0},{1,0,0},{1,1,0},{0,1,0}},{{0,0,0},{1,0,0},{1,0,1},{0,0,1}},
        {{0,0,0},{1,0,0},{1,1,1},{0,1,1}}
    };
    static void set(Object o,String name,Object value)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);f.set(o,value);}
    static void require(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field singleton=u.getDeclaredField("theUnsafe");singleton.setAccessible(true);
        LodMesher.Input input=(LodMesher.Input)u.getMethod("allocateInstance",Class.class).invoke(singleton.get(null),LodMesher.Input.class);
        set(input,"indexed",true);set(input,"key",0x123456789abcdefL);set(input,"version",42);set(input,"good",true);set(input,"complete",true);set(input,"anchorX",-8192);set(input,"anchorZ",16384);
        LodMesher mesher=new LodMesher();Method finish=LodMesher.class.getDeclaredMethod("finish",LodMesher.Input.class);finish.setAccessible(true);
        LodMesher.PayloadPool pool = new LodMesher.PayloadPool();
        LodMesher pooledMesher = new LodMesher(pool);
        Random r=new Random(0xB0FFE12L);long observedAllocation=-1,oldAllocation=-1;
        com.sun.management.ThreadMXBean allocation=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        if(allocation.isThreadAllocatedMemorySupported())allocation.setThreadAllocatedMemoryEnabled(true);
        for(int test=0;test<101;test++){
            int quads=test==100?25000:8+r.nextInt(256),length=quads*96;int[] direction=new int[quads],counts=new int[7];
            ByteBuffer source=ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
            float[] bounds={Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY};
            for(int q=0;q<quads;q++){
                int d=r.nextInt(7);direction[q]=d;counts[d]+=4;float[] origin={r.nextInt(65536)-32768,r.nextInt(320),r.nextInt(65536)-32768};
                for(float[] point:FACE[d]){
                    for(int axis=0;axis<3;axis++){float p=origin[axis]+point[axis];source.putFloat(p);bounds[axis]=Math.min(bounds[axis],p);bounds[axis+3]=Math.max(bounds[axis+3],p);}
                    source.putInt(r.nextInt()).putInt(r.nextInt()).putInt(r.nextInt());
                }
            }
            byte[] expected=new byte[length];int next=0;
            for(int d=0;d<7;d++)for(int q=0;q<quads;q++)if(direction[q]==d){System.arraycopy(source.array(),q*96,expected,next,96);next+=96;}
            ByteBuffer worker=ByteBuffer.allocate(length+4096).order(ByteOrder.LITTLE_ENDIAN);Arrays.fill(worker.array(),(byte)0xA7);worker.put(source.array());
            set(mesher,"buf",worker);set(mesher,"minY",4);set(mesher,"maxY",320);
            if (test == 100) finish.invoke(mesher, input); // Warm the reusable direction scratch before measuring output allocation.
            long before=allocation.isThreadAllocatedMemorySupported()?allocation.getThreadAllocatedBytes(Thread.currentThread().getId()):0;
            LodMesher.Result result=(LodMesher.Result)finish.invoke(mesher,input);
            if(test==100&&allocation.isThreadAllocatedMemorySupported()){
                observedAllocation=allocation.getThreadAllocatedBytes(Thread.currentThread().getId())-before;
                require(observedAllocation<length*1.25+4096,"Finalization still allocates a second full vertex array: "+observedAllocation);
                long oldBefore=allocation.getThreadAllocatedBytes(Thread.currentThread().getId());
                LodMesher.Result oldPath=new LodMesher.Result(input,Arrays.copyOf(worker.array(),length),quads*4,4,320);
                oldAllocation=allocation.getThreadAllocatedBytes(Thread.currentThread().getId())-oldBefore;
                require(Arrays.equals(oldPath.data,result.data)&&oldAllocation-observedAllocation>=length-4096,"Original clone/sort reference did not agree");
            }
            require(result.data.length==length&&result.vertexCount==quads*4,"Unused worker capacity leaked into mesh");
            require(Arrays.equals(result.data,expected)&&Arrays.equals(result.faceCounts,counts)&&Arrays.equals(result.bounds,bounds),"Face partition, payload, bounds or stable order changed");
            require(result.key==input.key&&result.version==42&&result.anchorX==-8192&&result.anchorZ==16384&&result.good&&result.complete,"Result metadata changed");
            set(pooledMesher, "buf", worker);
            set(input, "packedMaterials", (test & 1) == 0);
            LodMesher.Result reference = (LodMesher.Result) finish.invoke(mesher, input);
            LodMesher.Result pooled = (LodMesher.Result) finish.invoke(pooledMesher, input);
            require(pooled.dataLength == reference.dataLength && pooled.data.length >= pooled.dataLength
                    && Arrays.equals(pooled.data, 0, pooled.dataLength, reference.data, 0, reference.dataLength)
                    && Arrays.equals(pooled.faceCounts, counts) && Arrays.equals(pooled.bounds, bounds), "Pooled payload changed the mesh");
            pooled.releasePayload();
            pooled.releasePayload();
            if (test < 100) {
                byte[] recycled = pool.borrow(pooled.dataLength);
                byte[] simultaneous = pool.borrow(pooled.dataLength);
                require(recycled == pooled.data && simultaneous != recycled, "Payload lease was lost or shared");
                pool.release(simultaneous);
                pool.release(recycled);
            }
            set(input, "packedMaterials", false);
            Arrays.fill(worker.array(),(byte)0x7F);require(Arrays.equals(result.data,expected),"Returned mesh aliases worker storage");
        }
        set(input,"indexed",false);ByteBuffer triangles=ByteBuffer.allocate(4096);byte[] payload=new byte[3*24];r.nextBytes(payload);triangles.put(payload);set(mesher,"buf",triangles);
        LodMesher.Result legacy=(LodMesher.Result)finish.invoke(mesher,input);Arrays.fill(triangles.array(),(byte)0);
        require(Arrays.equals(legacy.data,payload)&&legacy.faceCounts==null&&legacy.bounds==null,"Nonindexed ownership or payload changed");
        triangles.clear();triangles.put(payload);set(pooledMesher,"buf",triangles);
        LodMesher.Result pooledLegacy=(LodMesher.Result)finish.invoke(pooledMesher,input);
        require(pooledLegacy.dataLength==payload.length && Arrays.equals(pooledLegacy.data,0,pooledLegacy.dataLength,payload,0,payload.length),"Pooled nonindexed payload changed");
        pooledLegacy.releasePayload();
        set(input,"indexed",true);set(mesher,"buf",ByteBuffer.allocate(1024));set(mesher,"minY",Integer.MAX_VALUE);set(mesher,"maxY",Integer.MIN_VALUE);
        LodMesher.Result empty=(LodMesher.Result)finish.invoke(mesher,input);require(empty.data.length==0&&empty.vertexCount==0&&empty.minY==0&&empty.maxY==0,"Empty mesh changed");
        for (int capacity = 512; capacity <= 262144; capacity *= 2) {
            byte[][] returned = new byte[16][capacity];
            for (byte[] array : returned) pool.release(array);
            int retained = 0;
            for (int i = 0; i < returned.length; ++i) {
                byte[] leased = pool.borrow(capacity);
                for (byte[] array : returned) if (array == leased) ++retained;
            }
            require(retained <= 8, "Pool retained more than eight arrays of size " + capacity);
        }
        System.out.println("PASS: 101 stable face partitions match independent payload/count/bounds oracle; worker padding and mutation cannot escape; legacy/empty paths hold; 2400000-byte output allocated "+observedAllocation+" bytes versus "+oldAllocation+" through the original clone/sort path");
        System.out.println("PASS: pooled packed, interleaved and legacy payloads preserve their written bytes, retain exclusive leases and stay within the bucket limits");
    }
}

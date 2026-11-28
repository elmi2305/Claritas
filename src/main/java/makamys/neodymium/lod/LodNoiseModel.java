package makamys.neodymium.lod;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import net.minecraft.src.NoiseGeneratorOctaves;
import net.minecraft.src.NoiseGeneratorPerlin;
import org.lwjgl.BufferUtils;

/** Immutable seeded octaves; reflection is by unique field type, independent of runtime mappings. */
public final class LodNoiseModel {
    public static final int OCTAVE_BYTES=2080, OCTAVES=56;
    private static final Field COLLECTION=field(NoiseGeneratorOctaves.class,NoiseGeneratorPerlin[].class);
    private static final Field PERMUTATION=field(NoiseGeneratorPerlin.class,int[].class);
    final NoiseGeneratorOctaves[] generators;
    final ByteBuffer packed;
    final LodBiomePoint biomePoint;

    public LodNoiseModel(NoiseGeneratorOctaves low,NoiseGeneratorOctaves high,NoiseGeneratorOctaves blend,NoiseGeneratorOctaves depth,long seed) {
        biomePoint=new LodBiomePoint(seed);
        generators=new NoiseGeneratorOctaves[]{low,high,blend,depth};
        packed=BufferUtils.createByteBuffer(OCTAVES*OCTAVE_BYTES);
        int[] sizes={16,16,8,16};
        for(int group=0;group<4;++group){
            NoiseGeneratorPerlin[] octaves=octaves(generators[group]);
            if(octaves.length!=sizes[group])throw new IllegalArgumentException("Unexpected terrain octaves");
            for(NoiseGeneratorPerlin octave:octaves){
                packed.putDouble(octave.xCoord).putDouble(octave.yCoord).putDouble(octave.zCoord).putDouble(scale(group,false));
                int[] permutation=permutation(octave);
                if(permutation.length!=512)throw new IllegalArgumentException("Unexpected permutation size");
                for(int value:permutation)packed.putInt(value);
            }
        }
        packed.flip();
    }

    static NoiseGeneratorPerlin[] octaves(NoiseGeneratorOctaves generator) {
        return (NoiseGeneratorPerlin[]) value(COLLECTION, generator);
    }

    static int[] permutation(NoiseGeneratorPerlin octave) {
        return (int[]) value(PERMUTATION, octave);
    }

    private static Object value(Field field, Object owner) {
        try { return field.get(owner); }
        catch (IllegalAccessException error) { throw new IllegalStateException(error); }
    }

    private static Field field(Class<?> owner,Class<?> type){
        Field result=null;
        for(Field candidate:owner.getDeclaredFields())if(candidate.getType()==type){
            if(result!=null)throw new IllegalStateException("Ambiguous noise state in "+owner);result=candidate;
        }
        if(result==null)throw new IllegalStateException("Missing noise state in "+owner);
        result.setAccessible(true);return result;
    }
    static double scale(int group,boolean vertical){return group==3?(vertical?1:200):group==2?684.412/(vertical?160:80):684.412;}
}

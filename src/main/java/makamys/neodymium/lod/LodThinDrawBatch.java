package makamys.neodymium.lod;

import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/** Pack consecutive single-quad commands without changing their triangle order. */
final class LodThinDrawBatch {
    static final int COMMAND_WORDS = 5;
    static final int QUAD_INDICES = 6;
    static final int BASE_INDEX_COUNT = 16384 * QUAD_INDICES;
    static final int EXTRA_INDEX_COUNT = 32768 * QUAD_INDICES;

    /** One page and geometry origin at a time. Positions are command words. */
    static void appendGroup(IntBuffer source, int first, int words, IntBuffer target, ShortBuffer indices) {
        int end = first + words;
        for (int at = first; at < end;) {
            int remaining = indices.remaining() / QUAD_INDICES;
            if (source.get(at) != QUAD_INDICES || remaining < 3) {
                copy(source, at, target);
                at += COMMAND_WORDS;
                continue;
            }
            int min = source.get(at + 3), max = min;
            int stop = at + COMMAND_WORDS, count = 1;
            while (stop < end && count < remaining && source.get(stop) == QUAD_INDICES) {
                int vertex = source.get(stop + 3);
                int nextMin = Math.min(min, vertex), nextMax = Math.max(max, vertex);
                if (nextMax - nextMin > 65532) break;
                min = nextMin;
                max = nextMax;
                stop += COMMAND_WORDS;
                ++count;
            }
            // Three commands are the first group where 16-bit indices and
            // one command together cost less than the original command words.
            if (count < 3) {
                copy(source, at, target);
                at += COMMAND_WORDS;
                continue;
            }
            target.put(count * QUAD_INDICES).put(1).put(BASE_INDEX_COUNT + indices.position()).put(min).put(0);
            for (; at < stop; at += COMMAND_WORDS) {
                int b = source.get(at + 3) - min;
                indices.put((short)b).put((short)(b + 1)).put((short)(b + 2))
                        .put((short)b).put((short)(b + 2)).put((short)(b + 3));
            }
        }
    }

    private static void copy(IntBuffer source, int at, IntBuffer target) {
        for (int word = 0; word < COMMAND_WORDS; ++word) target.put(source.get(at + word));
    }

    private LodThinDrawBatch() {}
}

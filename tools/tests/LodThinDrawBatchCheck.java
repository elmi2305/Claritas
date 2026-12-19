package makamys.neodymium.lod;

import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Random;

public final class LodThinDrawBatchCheck {
    private static final int[] CORNERS = {0, 1, 2, 0, 2, 3};

    public static void main(String[] args) {
        Random random = new Random(0x7468696eL);
        long before = 0, after = 0;
        for (int trial = 0; trial < 3000; ++trial) {
            IntBuffer source = IntBuffer.allocate(256), target = IntBuffer.allocate(256);
            ShortBuffer indices = ShortBuffer.allocate(trial % 120);
            for (int group = 0; group < 4; ++group) {
                source.clear();
                int count = 2 + random.nextInt(39);
                int pageOffset = random.nextInt(512) * 4096;
                for (int i = 0; i < count; ++i) {
                    int vertex = pageOffset + (i < 3 ? i * 32768 : 4 * random.nextInt(20000));
                    int quads = i < 5 || random.nextInt(4) > 0 ? 1 : random.nextInt(128) + 2;
                    source.put(quads * 6).put(1).put(0).put(vertex).put(0);
                }
                source.flip();
                target.clear();
                LodThinDrawBatch.appendGroup(source, 0, source.limit(), target, indices);
                target.flip();
                int expectedCommand = 0, expectedIndex = 0;
                for (int at = 0; at < target.limit(); at += 5) {
                    int length = target.get(at), start = target.get(at + 2), base = target.get(at + 3);
                    for (int i = 0; i < length; ++i) {
                        int actual = base + (start == 0 ? i / 6 * 4 + CORNERS[i % 6]
                                : indices.get(start - LodThinDrawBatch.BASE_INDEX_COUNT + i) & 65535);
                        int expected = source.get(expectedCommand + 3) + expectedIndex / 6 * 4 + CORNERS[expectedIndex % 6];
                        if (actual != expected) throw new AssertionError("Triangle index sequence changed");
                        if (++expectedIndex == source.get(expectedCommand)) {
                            expectedCommand += 5;
                            expectedIndex = 0;
                        }
                    }
                }
                if (expectedCommand != source.limit()) throw new AssertionError("A quad was lost");
                before += count;
                after += target.limit() / 5;
            }
        }
        if (after >= before * 0.96) throw new AssertionError("Fixture did not exercise batching");
        System.out.println("PASS: identical ordered triangles in 12000 groups; " + before + " commands to " + after);
    }
}

package makamys.neodymium.lod;

import java.util.Arrays;
import java.util.Random;
import net.minecraft.src.NoiseGeneratorOctaves;

/** Compare every value with the game's exact octave order, including buffer reuse. */
public final class LodDensityNoiseCheck {
    public static void main(String[] args) {
        Random random = new Random(16544526493L);
        int[] edges = {0, -4, 4, -7500000, 7499996, -24512, 24512};
        int fields = 0;
        for (int run = 0; run < 20; ++run) {
            long seed = run == 0 ? Long.MIN_VALUE : run == 1 ? Long.MAX_VALUE : random.nextLong();
            Random worldRandom = new Random(seed);
            for (int group = 0; group < 3; ++group) {
                NoiseGeneratorOctaves reference = new NoiseGeneratorOctaves(worldRandom, group == 2 ? 8 : 16);
                double horizontal = LodNoiseModel.scale(group, false), vertical = LodNoiseModel.scale(group, true);
                LodDensityNoise candidate = new LodDensityNoise(reference, horizontal, vertical);
                double[] expected = new double[440], actual = new double[440];
                for (int query = 0; query < 80; ++query) {
                    int x = query < edges.length ? edges[query] : (random.nextInt(3750000) - 1875000) * 4;
                    int z = query < edges.length ? edges[edges.length - 1 - query] : (random.nextInt(3750000) - 1875000) * 4;
                    Arrays.fill(expected, Double.NaN);
                    Arrays.fill(actual, Double.NaN);
                    reference.generateNoiseOctaves(expected, x, 0, z, 5, 17, 5, horizontal, vertical, horizontal);
                    if (candidate.fill(actual, x, z) != actual || !Arrays.equals(expected, actual))
                        throw new AssertionError("Density mismatch at seed " + seed + ", group " + group + ", " + x + "," + z);
                    if (query == 0) {
                        for (double[] buffer : new double[][]{null, new double[17]}) {
                            double[] fresh = candidate.fill(buffer, x, z);
                            if (fresh.length != 425 || !Arrays.equals(expected, 0, 425, fresh, 0, 425))
                                throw new AssertionError("Incorrect fresh field");
                        }
                    }
                    ++fields;
                }
            }
        }
        System.out.println("PASS: " + fields + " legacy density fields match bit for bit across all three groups and 20 seeds");
    }
}

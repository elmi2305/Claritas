package makamys.neodymium.lod;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.src.MathHelper;
import net.minecraft.src.NoiseGeneratorOctaves;
import net.minecraft.src.NoiseGeneratorPerlin;

/** The legacy 5×17×5 terrain field with seed-dependent vertical work prepared once per worker. */
public final class LodDensityNoise {
    private static final int WIDTH = 5;
    private static final int HEIGHT = 17;
    private static final int LENGTH = WIDTH * WIDTH * HEIGHT;
    private static final AtomicInteger preparedFields = new AtomicInteger();
    private final Octave[] octaves;
    private final int[] zCells = new int[WIDTH];
    private final double[] zFractions = new double[WIDTH];
    private final double[] zFades = new double[WIDTH];

    static int preparedFields() { return preparedFields.get(); }

    public LodDensityNoise(NoiseGeneratorOctaves source, double horizontalScale, double verticalScale) {
        NoiseGeneratorPerlin[] seeded = LodNoiseModel.octaves(source);
        octaves = new Octave[seeded.length];
        double frequency = 1;
        for (int i = 0; i < octaves.length; ++i) {
            octaves[i] = new Octave(seeded[i], horizontalScale, verticalScale, frequency);
            frequency *= .5;
        }
        preparedFields.incrementAndGet();
    }

    public double[] fill(double[] values, int gridX, int gridZ) {
        if (values == null || values.length < LENGTH) values = new double[LENGTH];
        else Arrays.fill(values, 0);
        for (Octave octave : octaves) addOctave(octave, values, gridX, gridZ);
        return values;
    }

    private void addOctave(Octave octave, double[] values, int gridX, int gridZ) {
        double originX = wrap(gridX * octave.frequency * octave.horizontalScale);
        double originZ = wrap(gridZ * octave.frequency * octave.horizontalScale);
        double stride = octave.horizontalScale * octave.frequency;
        for (int col = 0; col < WIDTH; ++col) {
            double z = originZ + col * stride + octave.zOffset;
            int cell = MathHelper.floor_double(z);
            zCells[col] = cell & 255;
            zFractions[col] = z - cell;
            zFades[col] = fade(zFractions[col]);
        }
        int[] permutation = octave.permutation, yCells = octave.yCells;
        double[] yFractions = octave.yFractions, yFades = octave.yFades;
        double amplitude = octave.amplitude;
        int index = 0;
        for (int col = 0; col < WIDTH; ++col) {
            double x = originX + col * stride + octave.xOffset;
            int cell = MathHelper.floor_double(x);
            x -= cell;
            double nextX = x - 1;
            double blendX = fade(x);
            int hashX = permutation[cell & 255], hashEast = permutation[(cell & 255) + 1];
            for (int row = 0; row < WIDTH; ++row) {
                int cellZ = zCells[row];
                double z = zFractions[row], nextZ = z - 1, blendZ = zFades[row];
                double lower = 0, upper = 0, lowerFar = 0, upperFar = 0;
                for (int layer = 0; layer < HEIGHT; ++layer) {
                    int cellY = yCells[layer];
                    if (cellY >= 0) {
                        int a = hashX + cellY, b = hashEast + cellY;
                        int a0 = permutation[a] + cellZ, a1 = permutation[a + 1] + cellZ;
                        int b0 = permutation[b] + cellZ, b1 = permutation[b + 1] + cellZ;
                        double y = yFractions[layer], below = y - 1;
                        lower = lerp(blendX, gradient(permutation[a0], x, y, z), gradient(permutation[b0], nextX, y, z));
                        upper = lerp(blendX, gradient(permutation[a1], x, below, z), gradient(permutation[b1], nextX, below, z));
                        lowerFar = lerp(blendX, gradient(permutation[a0 + 1], x, y, nextZ), gradient(permutation[b0 + 1], nextX, y, nextZ));
                        upperFar = lerp(blendX, gradient(permutation[a1 + 1], x, below, nextZ), gradient(permutation[b1 + 1], nextX, below, nextZ));
                    }
                    double blendY = yFades[layer];
                    double value = lerp(blendZ, lerp(blendY, lower, upper), lerp(blendY, lowerFar, upperFar));
                    values[index++] += value * amplitude;
                }
            }
        }
    }

    private static double wrap(double value) {
        long whole = MathHelper.floor_double_long(value);
        return (value - whole) + whole % 16777216L;
    }

    private static double fade(double fraction) {
        return fraction * fraction * fraction * (fraction * (fraction * 6 - 15) + 10);
    }

    private static double lerp(double t, double left, double right) {
        return left + t * (right - left);
    }

    private static double gradient(int hash, double x, double y, double z) {
        int direction = hash & 15;
        double first = direction < 8 ? x : y;
        double second = direction < 4 ? y : (direction == 12 || direction == 14 ? x : z);
        // Flip the IEEE signs instead of branching on two more permutation bits.
        long firstSign = (long) (direction & 1) << 63;
        long secondSign = (long) (direction & 2) << 62;
        return Double.longBitsToDouble(Double.doubleToRawLongBits(first) ^ firstSign)
                + Double.longBitsToDouble(Double.doubleToRawLongBits(second) ^ secondSign);
    }

    private static final class Octave {
        final int[] permutation;
        final double horizontalScale, frequency, amplitude, xOffset, zOffset;
        final int[] yCells = new int[HEIGHT];
        final double[] yFractions = new double[HEIGHT], yFades = new double[HEIGHT];

        Octave(NoiseGeneratorPerlin noise, double horizontalScale, double verticalScale, double frequency) {
            this.permutation = LodNoiseModel.permutation(noise);
            this.xOffset = noise.xCoord;
            this.zOffset = noise.zCoord;
            this.horizontalScale = horizontalScale;
            this.frequency = frequency;
            amplitude = 1 / frequency;
            double stride = verticalScale * frequency;
            int previous = -1;
            for (int layer = 0; layer < HEIGHT; ++layer) {
                double y = layer * stride + noise.yCoord;
                int cell = MathHelper.floor_double(y);
                int wrapped = cell & 255;
                // The legacy generator reuses the original gradients while the wrapped cell stays the same.
                yCells[layer] = wrapped == previous ? -1 : wrapped;
                yFractions[layer] = y - cell;
                yFades[layer] = fade(yFractions[layer]);
                previous = wrapped;
            }
        }
    }
}

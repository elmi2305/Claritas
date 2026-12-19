import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Replay brief coarsening between three observations of a stationary,
 * fully zoomed view. This counts sampled ownership excursions, not
 * unique tiles, continuously displayed frames or proven rebuilds.
 */
public final class HorizonTransientReport {
    private static final int WIDTH = 240, SAMPLES = WIDTH * 135, STRIDE = 8;
    private static final int[][] WINDOWS = {{880, 950, 1100}, {1230, 1500, 1750}};

    private static int level(ByteBuffer field, int frame, int sample) {
        return field.get((frame * SAMPLES + sample) * STRIDE) & 255;
    }

    private static void report(Path dir) throws Exception {
        String prefix = "film-oblique-64";
        ByteBuffer field = ByteBuffer.wrap(Files.readAllBytes(dir.resolve(prefix + "-wide-field.bin")));
        List<String> lines = Files.readAllLines(dir.resolve(prefix + "-timeline.csv"));
        if (lines.size() < 2 || (lines.size() - 1L) * SAMPLES * STRIDE != field.capacity()) {
            throw new IllegalArgumentException("Field and timeline do not match: " + dir);
        }

        Map<Integer, Integer> index = new HashMap<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] row = lines.get(i).split(",");
            if (Double.parseDouble(row[3]) != 64) continue;
            int target = Integer.parseInt(row[0]);
            if (index.put(target, i - 1) != null) throw new IllegalArgumentException("Repeated target " + target);
        }

        for (int[] w : WINDOWS) {
            if (!index.containsKey(w[0]) || !index.containsKey(w[1]) || !index.containsKey(w[2])) continue;
            int left = index.get(w[0]), center = index.get(w[1]), right = index.get(w[2]);
            if (!(left < center && center < right)) throw new IllegalArgumentException("Out-of-order timeline");
            int recovered = 0, foot = 0, support = 0, sky = 0, unknown = 0;
            for (int i = 0; i < SAMPLES; i++) {
                int a = level(field, left, i), b = level(field, center, i), c = level(field, right, i);
                if (a > 9 || c > 9) continue;
                if (b == 255) sky++;
                else if (b > 9) unknown++;
                else if (b > a && b > c) {
                    if (a == 0 && c == 0) recovered++;
                    // OpenGL's bottom 144 pixels occupy the first 18 grid rows.
                    if (i < 18 * WIDTH && b >= 4) foot++;
                    if (a == 3 && b == 6) support++;
                }
            }
            System.out.printf("%s,%d,%d,%d,%d,%d,%d,%d,%d%n",
                dir.getFileName(), w[0], w[1], w[2], recovered, foot, support, sky, unknown);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("Expected benchmark run folder(s)");
        System.out.println("run,beforeMs,targetMs,afterMs,L0LossRecovered,footL4Plus,L3ToL6Recovered,sky,unknown");
        for (String arg : args) report(Path.of(arg));
    }
}

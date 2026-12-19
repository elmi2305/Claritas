package makamys.neodymium.lod;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static makamys.neodymium.lod.LodMath.*;

/** Coarse samples become exact data in one child, and version 17 regions keep their original anchors. */
public final class LodNestedSamplingCheck {
    private final int[] colors = new int[CELL_COUNT];
    private final short[] states = new short[CELL_COUNT];
    private final int[] groundColors = new int[CELL_COUNT];

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private void apply(LodStore store, int cx, int cz, int minimumLevel, int height) {
        LodSample sample = new LodSample(cx, cz, LodSample.SOURCE_DISK);
        Arrays.fill(sample.height, (short) height);
        Arrays.fill(sample.groundHeight, (short) height);
        store.applySample(sample, colors, colors, states, states, sample.groundHeight, groundColors, minimumLevel, 1);
    }

    private void checkChildren() {
        for (int parentLevel = 6; parentLevel <= MAX_LEVEL; ++parentLevel) {
            int span = 1 << (parentLevel - 4);
            int representative = coarseSampleOffset(parentLevel);
            check(Math.abs((representative + .5) / span - .5) <= .25, "Sample moved to cell edge");
            check((representative & ((span >> 1) - 1)) == coarseSampleOffset(parentLevel - 1), "Non-nested offset");
            LodStore store = new LodStore(region -> region.state = LodStore.REGION_LOADED, false);
            store.maxLevel = parentLevel;
            int tx = -42, tz = 27;
            for (int z = 0; z < CELLS; ++z) for (int x = 0; x < CELLS; ++x) {
                apply(store, coarseSampleChunk(parentLevel, tx, x), coarseSampleChunk(parentLevel, tz, z),
                        parentLevel - 1, 60 + (x * 31 + z) % 70);
            }
            check(store.get(parentLevel, tx, tz).isCompleteFor(), "Parent grid incomplete");
            int childLevel = parentLevel - 1;
            for (int z = 0; z < 2; ++z) for (int x = 0; x < 2; ++x) {
                LodTile child = store.get(childLevel, tx * 2 + x, tz * 2 + z);
                check(child.exact == CELL_COUNT / 4, "Child did not reuse one quarter of its samples");
                for (int i = 0; i < CELL_COUNT; ++i) {
                    int cx = coarseSampleChunk(childLevel, child.tx, i & 15);
                    int cz = coarseSampleChunk(childLevel, child.tz, i >> 4);
                    if ((child.flags[i] & LodTile.CENTER) != 0) {
                        check((cx & (span - 1)) == representative && (cz & (span - 1)) == representative,
                                "Sample marked exact at the wrong child coordinate");
                    } else apply(store, cx, cz, childLevel, 90);
                }
                check(child.isCompleteFor(), "Child did not finish from missing representatives");
            }
        }
    }

    private static void checkExtendedRoots() {
        check(rootLevel(512 / CELLS) == 9, "Default root changed");
        check(rootLevel(262144 / CELLS) == 13, "Established maximum preset root changed");
        int top = rootLevel(1048576 / CELLS);
        check(top == 15 && tileSizeBlocks(top) == 524288, "Million-block root was clamped");
        for (int level = 0; level <= MAX_LEVEL; ++level) {
            int size = tileSizeBlocks(level);
            int lo = Math.floorDiv(-30_000_000, size), hi = Math.floorDiv(29_999_999, size);
            long corner = tileKey(level, lo, hi);
            check(keyLevel(corner) == level && keyX(corner) == lo && keyZ(corner) == hi,
                    "Signed edge tile did not round-trip");
        }
    }

    private void checkCachedMidpoint() throws Exception {
        int level = 6, tx = -1, tz = 2;
        Path directory = Files.createTempDirectory("claritas-nested-lod");
        File cache = directory.toFile();
        int rx = tx >> REGION_SHIFT, rz = tz >> REGION_SHIFT;
        Path path = LodRegionIO.fileFor(cache, level, rx, rz).toPath();
        try {
            LodTile original = new LodTile(level, tx, tz);
            original.setCell(0, 80, 0, 0, 0, 0, (byte) (LodTile.KNOWN | LodTile.CENTER));
            LodRegionIO.write(cache, level, rx, rz, List.of(LodRegionIO.TileData.copyOf(original)));
            byte[] legacy;
            try (GZIPInputStream in = new GZIPInputStream(Files.newInputStream(path))) { legacy = in.readAllBytes(); }
            ByteBuffer.wrap(legacy).putInt(Integer.BYTES, 17);
            try (GZIPOutputStream out = new GZIPOutputStream(Files.newOutputStream(path))) { out.write(legacy); }

            LodStore store = new LodStore(region -> region.state = LodStore.REGION_LOADED, false);
            store.maxLevel = level;
            LodStore.Region region = store.regionFor(level, tx, tz);
            store.mergeLoaded(region, LodRegionIO.read(cache, level, rx, rz), 1);
            LodTile restored = store.get(level, tx, tz);
            check(restored.exact == 1 && restored.height[0] == 80 && (restored.flags[0] & LodTile.LEGACY_CENTER) != 0,
                    "Existing cache lost its exact midpoint data");
            int oldX = (tx << level) + 2, oldZ = (tz << level) + 2;
            apply(store, oldX, oldZ, level, 92);
            check(restored.height[0] == 92 && (restored.flags[0] & LodTile.LEGACY_CENTER) != 0,
                    "Saved terrain did not refresh the cached midpoint");
            LodRegionIO.write(cache, level, rx, rz, List.of(LodRegionIO.TileData.copyOf(restored)));
            check((LodRegionIO.read(cache, level, rx, rz).get(0).flags[0] & LodTile.LEGACY_CENTER) != 0,
                    "New cache version lost the previous sample coordinate");
            apply(store, coarseSampleChunk(level, tx, 0), coarseSampleChunk(level, tz, 0), level, 101);
            apply(store, oldX, oldZ, level, 73);
            check(restored.exact == 1 && restored.height[0] == 101 && (restored.flags[0] & LodTile.LEGACY_CENTER) == 0,
                    "A replaced midpoint overwrote the current representative");
        } finally {
            Files.deleteIfExists(path);
            Files.deleteIfExists(path.getParent());
            Files.deleteIfExists(directory);
        }
    }

    public static void main(String[] args) throws Exception {
        checkExtendedRoots();
        LodNestedSamplingCheck test = new LodNestedSamplingCheck();
        test.checkChildren();
        test.checkCachedMidpoint();
        System.out.println("PASS: all coarse child grids reuse 64 exact samples, finish with the remaining 192, and keep version 17 terrain usable");
    }
}

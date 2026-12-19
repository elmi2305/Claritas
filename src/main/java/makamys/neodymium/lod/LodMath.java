/* Derived from BTW-Community/Neodymium feature/slop-od, commit 5aee3d831c0fd5f048fc7f10ee2be85942b58ea0.
 * Copyright (C) makamys, Arminias and Neodymium contributors. SPDX-License-Identifier: LGPL-3.0-only
 * Adapted for Claritas. See COPYING.LGPL and COPYING.GPL. */
package makamys.neodymium.lod;

/**
 * Coordinate conventions of the LOD system.
 * <p>
 * A tile at level {@code L} is a 16x16 grid of cells, each cell {@code 2^L} blocks wide, so the tile
 * spans {@code 2^L} chunks ({@code 16 * 2^L} blocks) per side. Tile {@code (tx, tz)} at level {@code L}
 * covers chunks {@code [tx << L, (tx + 1) << L)}.
 */
public final class LodMath {
    public static final int CELLS = 16;
    public static final int CELL_COUNT = CELLS * CELLS;
    static final int PRESET_MAX_LEVEL = 14;
    /** Largest power-of-two tile needed to enclose the legal world on each axis. */
    public static final int MAX_LEVEL = 22;
    /** Regions group 16x16 tiles of the same level for disk storage. */
    public static final int REGION_SHIFT = 4;

    private LodMath() {}

    public static long tileKey(int level, int tx, int tz) {
        return ((long) level << 58) | ((tx & 0x1FFFFFFFL) << 29) | (tz & 0x1FFFFFFFL);
    }

    public static int keyLevel(long key) {
        return (int) (key >>> 58);
    }

    public static int keyX(long key) {
        return (int) (((key >>> 29) & 0x1FFFFFFFL) << 35 >> 35);
    }

    public static int keyZ(long key) {
        return (int) ((key & 0x1FFFFFFFL) << 35 >> 35);
    }

    public static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    public static int chunkKeyX(long key) {
        return (int) (key >> 32);
    }

    public static int chunkKeyZ(long key) {
        return (int) key;
    }

    public static long regionKeyOf(int level, int tx, int tz) {
        return tileKey(level, tx >> REGION_SHIFT, tz >> REGION_SHIFT);
    }

    /** Size of a tile at the given level, in blocks. */
    public static int tileSizeBlocks(int level) {
        return CELLS << level;
    }

    static int rootLevel(int distanceChunks) {
        return Math.max(9, Math.min(MAX_LEVEL, 31 - Integer.numberOfLeadingZeros(Math.max(1, distanceChunks - 1))));
    }

    /** A representative chunk near the cell midpoint, shared with one of the four child cells. */
    static int coarseSampleOffset(int level) {
        int chunksPerCell = 1 << (level - 4);
        // Retain the smaller grid's low bits at every level. Alternating bits
        // keep the point near the center instead of converging on an edge.
        return (chunksPerCell - 1) & 0x55555555;
    }

    static int coarseSampleChunk(int level, int tile, int cell) {
        return (tile << level) + (cell << (level - 4)) + coarseSampleOffset(level);
    }

    /** Distance in the XZ plane from a point to an axis-aligned square. */
    public static double distToSquare(double px, double pz, double x0, double z0, double size) {
        double dx = Math.max(0, Math.max(x0 - px, px - (x0 + size)));
        double dz = Math.max(0, Math.max(z0 - pz, pz - (z0 + size)));
        return Math.sqrt(dx * dx + dz * dz);
    }
}

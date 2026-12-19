package makamys.neodymium.lod;

/** The horizontal block domain accepted by the supported Overworld. */
final class LodWorldBounds {
    static final int MIN = -30_000_000, END = 30_000_000;
    static final long WORLD_AREA = (END - (long)MIN) * (END - (long)MIN);
    static final int MIN_CHUNK = MIN / LodMath.CELLS, END_CHUNK = END / LodMath.CELLS;
    // Ceiling of the full diagonal, rounded up to whole chunks.
    static final int DIAGONAL = 84_852_816;

    static boolean insideChunk(int x, int z) {
        return x >= MIN_CHUNK && x < END_CHUNK && z >= MIN_CHUNK && z < END_CHUNK;
    }

    static int representative(int level, int tile, int cell) {
        return Math.max(MIN_CHUNK, Math.min(END_CHUNK - 1, LodMath.coarseSampleChunk(level, tile, cell)));
    }

    static boolean clippedRepresentative(int level, int tx, int tz, int cell) {
        int x = LodMath.coarseSampleChunk(level, tx, cell & 15);
        int z = LodMath.coarseSampleChunk(level, tz, cell >> 4);
        return !insideChunk(x, z);
    }

    static boolean isOuterCell(int level, int tx, int tz, int cell) {
        int x = (tx * LodMath.CELLS + (cell & 15)) << level;
        int z = (tz * LodMath.CELLS + (cell >> 4)) << level;
        return area(x, z, 1 << level) == 0;
    }

    static boolean needsClipping(int x, int z, int span) {
        return x < MIN || z < MIN || x + span > END || z + span > END;
    }

    static long area(long x, long z, int span) {
        return Math.max(0, Math.min(END, x + span) - Math.max(MIN, x))
                * Math.max(0, Math.min(END, z + span) - Math.max(MIN, z));
    }

    static double distance(double px, double pz, double x, double z, int span) {
        double left = Math.max(MIN, x), right = Math.min(END, x + span);
        double top = Math.max(MIN, z), bottom = Math.min(END, z + span);
        if (left >= right || top >= bottom) return Double.POSITIVE_INFINITY;
        double dx = Math.max(0, Math.max(left - px, px - right));
        double dz = Math.max(0, Math.max(top - pz, pz - bottom));
        return Math.sqrt(dx * dx + dz * dz);
    }

    static boolean touchesBoundary(double x, double z, double radius) {
        return x - radius <= MIN || z - radius <= MIN || x + radius >= END || z + radius >= END;
    }

    static double farthestCorner(double x,double z) {
        return Math.hypot(Math.max(Math.abs(x-MIN),Math.abs(x-END)),Math.max(Math.abs(z-MIN),Math.abs(z-END)));
    }

    static long drawArea(int level,int tx,int tz,int mask) {
        int span=LodMath.tileSizeBlocks(level);
        long x=tx*(long)span,z=tz*(long)span;
        if(mask==LodDrawSelection.FULL_DRAW_MASK)return area(x,z,span);
        int cellSpan=span/4;
        long covered=0;
        for(int i=0;i<16;++i)if((mask&(1<<i))!=0)
            covered+=area(x+(i&3)*cellSpan,z+(i>>2)*cellSpan,cellSpan);
        return covered;
    }

    static int firstRoot(double center,double radius,int span) {
        return Math.max(Math.floorDiv(MIN,span),(int)Math.floor((center-radius)/span));
    }

    static int lastRoot(double center,double radius,int span) {
        return Math.min(Math.floorDiv(END-1,span),(int)Math.floor((center+radius)/span));
    }

    private LodWorldBounds() {}
}

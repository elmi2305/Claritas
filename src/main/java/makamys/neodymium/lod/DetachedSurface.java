package makamys.neodymium.lod;

/** One elevated terrain layer per column. Zero denotes no detached surface. */
final class DetachedSurface {
    private DetachedSurface() {}

    static long pack(int bottom, int top, int topState, int bottomState, int biome) {
        return bottom | (long) top << 8 | (long) topState << 17 | (long) bottomState << 33 | (long) biome << 49;
    }

    static int bottom(long surface) { return (int) surface & 255; }
    static int top(long surface) { return (int) (surface >>> 8) & 511; }
    static int topState(long surface) { return (int) (surface >>> 17) & 65535; }
    static int bottomState(long surface) { return (int) (surface >>> 33) & 65535; }
    static int biome(long surface) { return (int) (surface >>> 49) & 255; }

    // Seven spare bits record the thickness of the foundation material.
    // Older samples with no thickness still have a one-block underside.
    static long withFoundation(long surface, int depth) {
        return surface | (long)Math.min(127,depth) << 57;
    }

    static int foundationTop(long surface) {
        return bottom(surface) + Math.max(1,(int)(surface >>> 57));
    }
}

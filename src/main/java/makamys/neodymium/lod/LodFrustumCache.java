package makamys.neodymium.lod;

import java.nio.FloatBuffer;
import makamys.neodymium.util.FrustumHelper;
import makamys.neodymium.renderer.WorldCurvature;

/** Client-thread visibility cache, keyed by the actual draw matrices and uploaded mesh bounds. */
final class LodFrustumCache {
    static final boolean REGIONS=Boolean.parseBoolean(System.getProperty("neodymium.lod.frustumRegions","false"));
    private final int[] matrixBits = new int[32];
    private final FrustumHelper frustum;
    private boolean initialized;
    private long revision;
    private double eyeX, eyeY, eyeZ;
    private float nativeYOffset;
    private float curvature, surfaceRadius;
    private final WorldCurvature.Bounds curved = new WorldCurvature.Bounds();
    long tests, hits;
    private final gnu.trove.map.hash.TLongByteHashMap regions=new gnu.trove.map.hash.TLongByteHashMap();
    long regionTests,regionAccepts,regionRejects;

    LodFrustumCache(FrustumHelper frustum) { this.frustum = frustum; }
    long revision(){return revision;}

    /** Absolute reads leave the caller's buffer positions untouched. */
    boolean update(FloatBuffer modelView, FloatBuffer projection, double x, double y, double z, float offset) {
        float nextCurvature = WorldCurvature.radiusAtEye((float)y);
        boolean changed = !initialized || x != eyeX || y != eyeY || z != eyeZ || offset != nativeYOffset
                || curvature != nextCurvature;
        for (int i = 0; i < 16; ++i) {
            int mv = Float.floatToRawIntBits(modelView.get(i));
            int proj = Float.floatToRawIntBits(projection.get(i));
            if (mv != matrixBits[i] || proj != matrixBits[i + 16]) changed = true;
            matrixBits[i] = mv;
            matrixBits[i + 16] = proj;
        }
        eyeX = x; eyeY = y; eyeZ = z; nativeYOffset = offset;
        curvature = nextCurvature;
        surfaceRadius = WorldCurvature.surfaceRadius(curvature, (float)y);
        initialized = true;
        if (changed) {++revision;regions.clear();}
        return changed;
    }

    boolean visible(LodTile tile) {
        if (tile.frustumOwner == this && tile.frustumRevision == revision
                && tile.frustumBoundsRevision == tile.meshBoundsRevision) {
            ++hits;
            return tile.frustumVisible;
        }
        ++tests;
        int size = LodMath.tileSizeBlocks(tile.level);
        double x = tile.tx * (double) size - eyeX, z = tile.tz * (double) size - eyeZ;
        int classification=0;
        if(curvature==0&&REGIONS&&tile.level<4&&tile.meshMinY>=-1&&tile.meshMaxY<=321){
            int rx=tile.tx>>(4-tile.level),rz=tile.tz>>(4-tile.level);
            long key=LodMath.chunkKey(rx,rz);byte cached=regions.get(key);
            if(cached==0){
                double gx=rx*256d-eyeX,gz=rz*256d-eyeZ;
                classification=frustum.classifyAABB(gx,-1-eyeY,gz,gx+256,321-eyeY+nativeYOffset,gz+256,1);
                regions.put(key,(byte)(classification+2));++regionTests;
            }else classification=cached-2;
        }
        if(classification>0){tile.frustumVisible=true;++regionAccepts;}
        else if(classification<0){tile.frustumVisible=false;++regionRejects;}
        else if (curvature > 0) {
            double overlap = Math.max(0.01, 0.02 * (1 << tile.level));
            curved.set(x - overlap, tile.meshMinY - eyeY + Math.min(0, nativeYOffset) - 1, z - overlap,
                    x + size + overlap, tile.meshMaxY - eyeY + Math.max(0, nativeYOffset) + 1, z + size + overlap,
                    curvature, surfaceRadius);
            tile.frustumVisible = frustum.testAABB(curved.minX, curved.minY, curved.minZ, curved.maxX, curved.maxY, curved.maxZ);
        }
        else tile.frustumVisible = frustum.testAABB(x, tile.meshMinY - eyeY, z,
                    x + size, tile.meshMaxY - eyeY + nativeYOffset, z + size);
        tile.frustumOwner = this;
        tile.frustumRevision = revision;
        tile.frustumBoundsRevision = tile.meshBoundsRevision;
        return tile.frustumVisible;
    }
}

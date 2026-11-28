package makamys.neodymium.lod;

import net.minecraft.src.AxisAlignedBB;

/** Encloses the native section bounds tested by the last clip pass. */
public final class NativeClipVolume {
    private boolean empty = true;
    private double minX, minY, minZ, maxX, maxY, maxZ;

    public void clear() {
        empty = true;
    }

    public void include(AxisAlignedBB box) {
        if (box == null) {
            empty = false;
            minX = Double.NaN;
        } else if (empty) {
            minX = box.minX;
            minY = box.minY;
            minZ = box.minZ;
            maxX = box.maxX;
            maxY = box.maxY;
            maxZ = box.maxZ;
            empty = false;
        } else {
            minX = Math.min(minX, box.minX);
            minY = Math.min(minY, box.minY);
            minZ = Math.min(minZ, box.minZ);
            maxX = Math.max(maxX, box.maxX);
            maxY = Math.max(maxY, box.maxY);
            maxZ = Math.max(maxZ, box.maxZ);
        }
    }

    /** Classifies the enclosure as inside (1), outside (-1), or uncertain (0).
     * The frustum snapshot contains the camera origin followed by six relative planes. */
    public int classify(double[] snapshot) {
        if (empty) return 0;
        double x0 = minX - snapshot[0], x1 = maxX - snapshot[0];
        double y0 = minY - snapshot[1], y1 = maxY - snapshot[1];
        double z0 = minZ - snapshot[2], z1 = maxZ - snapshot[2];
        boolean inside = true;
        for (int i = 3; i < snapshot.length; i += 4) {
            double a = snapshot[i], b = snapshot[i + 1], c = snapshot[i + 2], d = snapshot[i + 3];
            double high = a * (a >= 0 ? x1 : x0) + b * (b >= 0 ? y1 : y0) + c * (c >= 0 ? z1 : z0) + d;
            if (!Double.isFinite(high)) return 0;
            if (high < -1) return -1;
            double low = a * (a >= 0 ? x0 : x1) + b * (b >= 0 ? y0 : y1) + c * (c >= 0 ? z0 : z1) + d;
            inside &= Double.isFinite(low) && low > 1;
        }
        return inside ? 1 : 0;
    }
}

package makamys.neodymium.lod;

import java.util.List;
import makamys.neodymium.renderer.WorldCurvature;
import net.minecraft.src.ChunkCoordinates;
import net.minecraft.src.Vec3;

/** Picks a column from the visible LOD height field. The server resolves the real block height. */
final class LodTerrainPick {
    private final Vec3 eye;
    private final double dx, dz, slope;
    private final float radius, surfaceRadius;
    private final boolean vertical, downward;
    private final WorldCurvature.Position curved = new WorldCurvature.Position();

    LodTerrainPick(Vec3 eye, Vec3 look) {
        this.eye = eye;
        double horizontal = Math.hypot(look.xCoord, look.zCoord);
        vertical = horizontal < 1e-7;
        downward = look.yCoord < 0;
        dx = vertical ? 0 : look.xCoord / horizontal;
        dz = vertical ? 0 : look.zCoord / horizontal;
        slope = vertical ? 0 : look.yCoord / horizontal;
        radius = WorldCurvature.radiusAtEye(eye.yCoord);
        surfaceRadius = WorldCurvature.surfaceRadius(radius, eye.yCoord);
    }

    ChunkCoordinates pick(List<LodTile> visible) {
        if (vertical && !downward) return null;
        ChunkCoordinates hit = null;
        double closest = Double.POSITIVE_INFINITY;
        int bestLevel = Integer.MAX_VALUE;
        for (LodTile tile : visible) {
            int cellSize = 1 << tile.level;
            int tileSize = LodMath.tileSizeBlocks(tile.level);
            int x = tile.tx * tileSize, z = tile.tz * tileSize;
            if (entry(x, z, tileSize) > Math.min(exit(x, z, tileSize), closest)) continue;

            for (int cell = 0; cell < LodMath.CELL_COUNT; ++cell) {
                int cellX = cell & 15, cellZ = cell >> 4;
                int coverageBit = (cellX >> 2) + 4 * (cellZ >> 2);
                if ((tile.drawCoverageMask & (1 << coverageBit)) == 0
                        || (tile.flags[cell] & LodTile.KNOWN) == 0 || tile.height[cell] <= 0) continue;
                int left = x + cellX * cellSize, front = z + cellZ * cellSize;
                double start = entry(left, front, cellSize);
                double end = Math.min(exit(left, front, cellSize), closest);
                if (start > end) continue;
                double surface = tile.height[cell] + LodColors.surfaceOffset(tile.topState[cell] & 0xffff);
                double distance = intersect(surface, start, end);
                if (distance > closest || !Double.isFinite(distance)
                        || (distance == closest && tile.level >= bestLevel)) continue;
                int blockX = column(eye.xCoord + distance * dx, left, cellSize);
                int blockZ = column(eye.zCoord + distance * dz, front, cellSize);
                if (!LodWorldBounds.insideChunk(blockX >> 4, blockZ >> 4)) continue;
                if(tile.cutAt(blockX>>4,blockZ>>4))continue;
                closest = distance;
                bestLevel = tile.level;
                hit = new ChunkCoordinates(blockX, tile.height[cell] - 1, blockZ);
            }
        }
        return hit;
    }

    private double intersect(double height, double start, double end) {
        if (vertical) return eye.yCoord >= height ? 0 : Double.POSITIVE_INFINITY;
        if (end <= start) return Double.POSITIVE_INFINITY;
        if (aboveRay(height, start) >= 0) {
            // The ray meets the side of an elevated column as it enters the cell.
            return aboveRay(0, start) <= 0 ? start : Double.POSITIVE_INFINITY;
        }
        if (radius > 0) {
            // The curved surface can cross the ray twice. Look for the first crossing,
            // up to the point where the surface is highest relative to the ray.
            double peak = surfaceRadius * Math.atan(-slope);
            end = Math.min(end, peak);
        }
        if (end <= start || aboveRay(height, end) < 0) return Double.POSITIVE_INFINITY;
        while (end - start > 0.01) {
            double middle = (start + end) * 0.5;
            if (aboveRay(height, middle) < 0) start = middle;
            else end = middle;
        }
        return end;
    }

    private double aboveRay(double height, double distance) {
        WorldCurvature.curveRelative(curved, dx * distance, height - eye.yCoord, dz * distance, radius, surfaceRadius);
        return curved.y - slope * (dx * curved.x + dz * curved.z);
    }

    private double entry(int x, int z, int size) {
        return Math.max(0, Math.max(edge(eye.xCoord, dx, x, size, true), edge(eye.zCoord, dz, z, size, true)));
    }

    private double exit(int x, int z, int size) {
        return Math.min(edge(eye.xCoord, dx, x, size, false), edge(eye.zCoord, dz, z, size, false));
    }

    private static double edge(double origin, double direction, int min, int size, boolean entering) {
        if (direction == 0) {
            if (origin < min || origin >= min + size) return entering ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
            return entering ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        }
        return (min + ((direction > 0) == entering ? 0 : size) - origin) / direction;
    }

    private static int column(double coordinate, int min, int size) {
        return Math.max(min, Math.min(min + size - 1, (int) Math.floor(coordinate)));
    }
}

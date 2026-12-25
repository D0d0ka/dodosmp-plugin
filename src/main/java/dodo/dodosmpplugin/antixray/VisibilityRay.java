package dodo.dodosmpplugin.antixray;

/** Voxel traversal from a target to the observer; the target itself is not an occluder. */
public final class VisibilityRay {
    private VisibilityRay() {}

    @FunctionalInterface
    public interface Occlusion {
        boolean blocks(int x, int y, int z);
    }

    public static boolean clear(double x, double y, double z,
                                double eyeX, double eyeY, double eyeZ, Occlusion world) {
        int bx = floor(x), by = floor(y), bz = floor(z);
        int ex = floor(eyeX), ey = floor(eyeY), ez = floor(eyeZ);
        double dx = eyeX - x, dy = eyeY - y, dz = eyeZ - z;
        int sx = Double.compare(dx, 0), sy = Double.compare(dy, 0), sz = Double.compare(dz, 0);
        double tx = firstBoundary(x, bx, dx, sx);
        double ty = firstBoundary(y, by, dy, sy);
        double tz = firstBoundary(z, bz, dz, sz);
        double stepX = sx == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dx);
        double stepY = sy == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dy);
        double stepZ = sz == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dz);
        // A Manhattan bound also guarantees termination at exact grid edges.
        int remaining = Math.abs(ex - bx) + Math.abs(ey - by) + Math.abs(ez - bz);
        while (remaining-- > 0) {
            // Ties visit adjacent cells individually: a zero-width diagonal crack
            // must not disclose a sealed room.
            if (tx <= ty && tx <= tz) {
                bx += sx;
                tx += stepX;
            } else if (ty <= tz) {
                by += sy;
                ty += stepY;
            } else {
                bz += sz;
                tz += stepZ;
            }
            if (bx == ex && by == ey && bz == ez) return true;
            if (world.blocks(bx, by, bz)) return false;
        }
        return bx == ex && by == ey && bz == ez;
    }

    private static double firstBoundary(double coordinate, int block, double delta, int sign) {
        if (sign == 0) return Double.POSITIVE_INFINITY;
        return ((sign > 0 ? block + 1 : block) - coordinate) / delta;
    }

    private static int floor(double value) {
        return (int) Math.floor(value);
    }
}

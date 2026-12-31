package dodo.dodosmpplugin.command;

import net.minecraft.world.level.ChunkPos;

/** Streams chunks intersecting an area centered on block coordinates X=0, Z=0. */
final class PregenerationArea {
    enum Shape { CIRCLE, SQUARE }

    final int radius;
    final Shape shape;
    final long total;
    private final int extent;
    private int ring;
    private int edge;
    private int offset;

    PregenerationArea(int radius, Shape shape) {
        if (radius < 1 || radius > 100_000) throw new IllegalArgumentException("Radius must be between 1 and 100000 blocks");
        this.radius = radius;
        this.shape = shape;
        extent = (radius + 15) / 16;
        if (shape == Shape.SQUARE) {
            total = 4L * extent * extent;
        } else {
            long count = 0;
            for (int row = 0; row < extent; row++) {
                long nearestZ = 16L * row;
                long remaining = (long) radius * radius - nearestZ * nearestZ - 1;
                long maxX = (long) Math.sqrt(remaining);
                // Keep the count exact at integer square roots and circle boundaries.
                while ((maxX + 1) * (maxX + 1) <= remaining) maxX++;
                while (maxX * maxX > remaining) maxX--;
                count += 4 * (maxX / 16 + 1);
            }
            total = count;
        }
    }

    boolean contains(int chunkX, int chunkZ) {
        if (chunkX < -extent || chunkX >= extent || chunkZ < -extent || chunkZ >= extent) return false;
        if (shape == Shape.SQUARE) return true;
        long nearestX = 16L * (chunkX < 0 ? chunkX + 1 : chunkX);
        long nearestZ = 16L * (chunkZ < 0 ? chunkZ + 1 : chunkZ);
        // A chunk touching only the circle boundary has no area inside it.
        return nearestX * nearestX + nearestZ * nearestZ < (long) radius * radius;
    }

    boolean hasNext() { return ring < extent; }

    /** Visits one perimeter position. Null means this chunk is outside the circle. */
    ChunkPos next() {
        if (!hasNext()) throw new IllegalStateException("No more chunks");
        int low = -ring - 1;
        int high = ring;
        ChunkPos pos = switch (edge) {
            case 0 -> new ChunkPos(low + offset, low);
            case 1 -> new ChunkPos(high, low + offset);
            case 2 -> new ChunkPos(high - offset, high);
            default -> new ChunkPos(low, high - offset);
        };
        if (++offset == 2 * ring + 1) {
            offset = 0;
            if (++edge == 4) {
                edge = 0;
                ring++;
            }
        }
        return contains(pos.x, pos.z) ? pos : null;
    }
}

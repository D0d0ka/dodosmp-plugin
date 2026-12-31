package dodo.dodosmpplugin.command;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/** Enumerates placement cells, rather than testing every placement in every chunk. */
final class StructureCandidates {
    private final ChunkGeneratorStructureState state;
    private final int minX, minZ, maxX, maxZ;
    private final List<Cursor> cursors = new ArrayList<>();
    private long uniqueCandidates;
    private int cursorIndex;
    private long visited;
    private long skipped;
    private final long total;
    private final Predicate<StructurePlacement> needed;
    private StructurePlacement lastPlacement;

    StructureCandidates(ChunkGeneratorStructureState state, List<StructurePlacement> placements,
                        int minX, int minZ, int maxX, int maxZ) {
        this(state, placements, minX, minZ, maxX, maxZ,
                (minX + maxX + 1.0) * 8, (minZ + maxZ + 1.0) * 8, null);
    }

    StructureCandidates(ChunkGeneratorStructureState state, List<StructurePlacement> placements,
                        int minX, int minZ, int maxX, int maxZ, double centerX, double centerZ,
                        Predicate<StructurePlacement> needed) {
        this.state = state;
        this.needed = needed;
        this.minX = minX;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxZ = maxZ;
        long work = 0;
        for (StructurePlacement placement : placements.stream().distinct().toList()) {
            Cursor cursor;
            if (placement.getClass() == RandomSpreadStructurePlacement.class) {
                var spread = (RandomSpreadStructurePlacement) placement;
                int spacing = spread.spacing();
                cursor = new GridCursor(placement, Math.floorDiv(minX, spacing), Math.floorDiv(minZ, spacing),
                        Math.floorDiv(maxX, spacing), Math.floorDiv(maxZ, spacing), spacing, centerX, centerZ);
            } else if (placement.getClass() == ConcentricRingsStructurePlacement.class) {
                var rings = (ConcentricRingsStructurePlacement) placement;
                List<ChunkPos> positions = state.getRingPositionsFor(rings);
                var sorted = new ArrayList<>(positions == null ? List.<ChunkPos>of() : positions);
                sorted.sort(Comparator.comparingDouble(pos -> Math.max(
                        Math.abs(pos.getMiddleBlockX() - centerX), Math.abs(pos.getMiddleBlockZ() - centerZ))));
                cursor = new RingCursor(placement, sorted);
            } else {
                // Custom placements may have arbitrary rules. Keep the exhaustive fallback.
                cursor = new GridCursor(placement, minX, minZ, maxX, maxZ, 1, centerX, centerZ);
            }
            cursors.add(cursor);
            work += cursor.total;
        }
        total = work;
    }

    long visited() { return visited; }
    long total() { return total; }
    long skipped() { return skipped; }
    long uniqueCandidates() { return uniqueCandidates; }
    StructurePlacement lastPlacement() { return lastPlacement; }

    boolean hasNext() {
        while (cursorIndex < cursors.size()) {
            Cursor cursor = cursors.get(cursorIndex);
            if (!cursor.hasNext()) { cursorIndex++; continue; }
            if (needed == null || needed.test(cursor.placement)) return true;
            cursor.pruned = true;
            skipped += cursor.total - cursor.visited;
            cursorIndex++;
        }
        return cursorIndex < cursors.size();
    }

    /** One bounded placement step; null means that this step yields no new candidate. */
    ChunkPos next() {
        if (!hasNext()) throw new IllegalStateException("No more placement cells");
        Cursor cursor = cursors.get(cursorIndex);
        ChunkPos pos = cursor.next(state);
        cursor.visited++;
        visited++;
        if (pos.x < minX || pos.x > maxX || pos.z < minZ || pos.z > maxZ
                || !cursor.placement.isStructureChunk(state, pos.x, pos.z)) return null;
        // In an exhaustive scan an earlier hit has already been returned. Quota
        // pruning can leave an earlier hit unloaded, so adaptive scans instead
        // deduplicate actual confirmed structure starts in the survey.
        if (needed == null) {
            for (int i = 0; i < cursorIndex; i++) {
                if (cursors.get(i).placement.isStructureChunk(state, pos.x, pos.z)) return null;
            }
        }
        uniqueCandidates++;
        lastPlacement = cursor.placement;
        return pos;
    }

    private abstract static class Cursor {
        final StructurePlacement placement;
        final long total;
        long visited;
        boolean pruned;

        Cursor(StructurePlacement placement, long total) {
            this.placement = placement;
            this.total = total;
        }

        abstract boolean hasNext();
        abstract ChunkPos next(ChunkGeneratorStructureState state);
    }

    private static final class GridCursor extends Cursor {
        final int minX, minZ, maxX, maxZ, spacing, centerX, centerZ;
        int ring, edge, offset;
        boolean first = true;

        GridCursor(StructurePlacement placement, int minX, int minZ, int maxX, int maxZ, int spacing,
                   double centerX, double centerZ) {
            super(placement, (long) (maxX - minX + 1) * (maxZ - minZ + 1));
            this.minX = minX;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxZ = maxZ;
            this.spacing = spacing;
            this.centerX = Math.clamp((int) Math.floor(centerX / (16.0 * spacing)), minX, maxX);
            this.centerZ = Math.clamp((int) Math.floor(centerZ / (16.0 * spacing)), minZ, maxZ);
        }

        @Override boolean hasNext() { return visited < total; }

        @Override ChunkPos next(ChunkGeneratorStructureState state) {
            int x, z;
            if (first) {
                first = false;
                x = centerX;
                z = centerZ;
                ring = 1;
            } else {
                do {
                    x = centerX + switch (edge) {
                        case 0 -> -ring + offset;
                        case 1 -> ring;
                        case 2 -> ring - offset;
                        default -> -ring;
                    };
                    z = centerZ + switch (edge) {
                        case 0 -> -ring;
                        case 1 -> -ring + offset;
                        case 2 -> ring;
                        default -> ring - offset;
                    };
                    if (++offset == 2 * ring) {
                        offset = 0;
                        if (++edge == 4) { edge = 0; ring++; }
                    }
                } while (x < minX || x > maxX || z < minZ || z > maxZ);
            }
            ChunkPos pos = placement.getClass() == RandomSpreadStructurePlacement.class
                    ? ((RandomSpreadStructurePlacement) placement).getPotentialStructureChunk(state.getLevelSeed(), x * spacing, z * spacing)
                    : new ChunkPos(x, z);
            return pos;
        }
    }

    private static final class RingCursor extends Cursor {
        final List<ChunkPos> positions;
        int index;

        RingCursor(StructurePlacement placement, List<ChunkPos> positions) {
            super(placement, positions.size());
            this.positions = positions;
        }

        @Override boolean hasNext() { return index < positions.size(); }
        @Override ChunkPos next(ChunkGeneratorStructureState state) { return positions.get(index++); }
    }
}

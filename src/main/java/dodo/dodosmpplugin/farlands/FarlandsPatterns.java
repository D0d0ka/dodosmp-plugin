package dodo.dodosmpplugin.farlands;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

/** Image-inspired patterns using only local writes and inexpensive coordinate arithmetic. */
final class FarlandsPatterns {
    private static final int STRIP_SPACING = 24;
    private static final int GRID_PERIOD = 64;
    private record Strip(int offset, int width, int thickness, int height, boolean dotted, boolean snowy) {}
    private FarlandsPatterns() {}

    private static long hash(long value) {
        value = (value ^ value >>> 33) * 0xff51afd7ed558ccdL;
        return (value ^ value >>> 33) * 0xc4ceb9fe1a85ec53L;
    }

    private static Strip strip(long seed, int lane, int index, int bottom) {
        long value = hash(seed ^ (long) lane * 132897987541L ^ (long) index * 42317861L);
        boolean dotted = (value & 7) == 0;
        int width = dotted ? 1 : 2 + (int) ((value >>> 4) & 7);
        int offset = 1 + (int) ((value >>> 8) % (15 - width));
        return new Strip(offset, width, dotted ? 1 : 2 + (int) ((value >>> 16) & 3),
                bottom + STRIP_SPACING + index * STRIP_SPACING + (int) ((value >>> 20) & 7),
                dotted, ((value >>> 24) & 7) == 0);
    }

    private static int stripTop(long seed, int x, int lane, int index, Strip strip) {
        int segment = Math.floorDiv(x, 64);
        long salt = seed ^ (long) lane * 132897987541L ^ (long) index * 42317861L;
        int a = (int) (hash(salt ^ (long) segment * 341873128712L) & 3);
        int b = (int) (hash(salt ^ (long) (segment + 1) * 341873128712L) & 3);
        double t = Math.floorMod(x, 64) / 64.0;
        t = t * t * (3 - 2 * t);
        return strip.height + (int) Math.floor(a + (b - a) * t);
    }

    static void slices(ServerLevel level, ChunkAccess chunk) {
        int bottom = chunk.getMinY();
        int minX = chunk.getPos().getMinBlockX(), minZ = chunk.getPos().getMinBlockZ();
        int lane = Math.floorDiv(minZ, 16);
        int count = Math.max(1, (chunk.getHeight() - 48) / STRIP_SPACING);
        long seed = level.getSeed();
        boolean overworld = level.dimension().equals(Level.OVERWORLD);
        BlockState body = material(level);
        var pos = new BlockPos.MutableBlockPos();
        // Keep only the lowest bedrock layer: no solid base or vertical cross-walls.
        for (int x = minX; x < minX + 16; x++) for (int z = minZ; z < minZ + 16; z++)
            write(chunk, pos, x, bottom, z, Blocks.BEDROCK.defaultBlockState());
        for (int index = 0; index < count; index++) {
            Strip strip = strip(seed, lane, index, bottom);
            for (int x = minX; x < minX + 16; x++) {
                if (strip.dotted && Math.floorMod(x, 8) != 0) continue;
                int top = stripTop(seed, x, lane, index, strip);
                for (int z = minZ + strip.offset; z < minZ + strip.offset + strip.width; z++) {
                    for (int depth = strip.thickness - 1; depth >= 0; depth--) {
                        BlockState state = !overworld ? body : depth == 0
                                ? (strip.snowy ? Blocks.SNOW_BLOCK.defaultBlockState() : Blocks.GRASS_BLOCK.defaultBlockState())
                                : depth <= 2 ? Blocks.DIRT.defaultBlockState() : body;
                        write(chunk, pos, x, top - depth, z, state);
                    }
                }
            }
        }
        var kind = FarlandsTerrain.structure(seed, chunk.getPos());
        long choice = hash(seed ^ chunk.getPos().toLong() ^ 0x5deece66dL);
        int buildingLevel = -1;
        if (kind != FarlandsTerrain.Structure.NONE) {
            int first = (int) ((choice >>> 8) % count);
            for (int step = 0; step < count; step++) {
                int index = (first + step) % count;
                Strip strip = strip(seed, lane, index, bottom);
                if (!strip.dotted && strip.width >= 4) { buildingLevel = index; break; }
            }
            if (buildingLevel < 0) buildingLevel = first;
        }
        if (overworld && (choice & 3) == 0) {
            for (int attempt = 0; attempt < 2; attempt++) {
                int index = (int) ((choice >>> (16 + attempt * 8)) % count);
                Strip strip = strip(seed, lane, index, bottom);
                if (index == buildingLevel || strip.dotted || strip.snowy || strip.width < 5) continue;
                int x = minX + 4 + (int) ((choice >>> (32 + attempt * 4)) & 7);
                int z = minZ + strip.offset + strip.width / 2;
                tree(chunk, pos, x, stripTop(seed, x, lane, index, strip) + 1, z, choice);
            }
        }
        if (buildingLevel >= 0) {
            Strip strip = strip(seed, lane, buildingLevel, bottom);
            int ground = stripTop(seed, minX + 8, lane, buildingLevel, strip) + 1;
            FarlandsTerrain.build(chunk, kind, ground);
        }
    }

    private static void tree(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int x, int y, int z, long choice) {
        int trunk = 4 + (int) ((choice >>> 40) & 1);
        var leaves = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        for (int dy = 0; dy < trunk; dy++) write(chunk, pos, x, y + dy, z, Blocks.OAK_LOG.defaultBlockState());
        int crown = y + trunk;
        for (int dy = -1; dy <= 1; dy++) {
            int radius = dy == 1 ? 1 : 2;
            for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                if (Math.abs(dx) == radius && Math.abs(dz) == radius) continue;
                if (dx == 0 && dz == 0 && dy == -1) continue;
                write(chunk, pos, x + dx, crown + dy, z + dz, leaves);
            }
        }
        for (int side : new int[]{-1, 1}) {
            var vine = Blocks.VINE.defaultBlockState().setValue(side < 0 ? VineBlock.EAST : VineBlock.WEST, true);
            for (int dy = 1; dy <= 3; dy++) write(chunk, pos, x + side * 2, crown - dy, z, vine);
        }
    }

    static void terraces(ServerLevel level, ChunkAccess chunk) {
        int bottom = chunk.getMinY(), ceiling = bottom + chunk.getHeight();
        int floor = Math.min(ceiling - 40, Math.max(bottom + 40, 63));
        int water = Math.max(bottom + 2, floor - 24);
        boolean overworld = level.dimension().equals(Level.OVERWORLD);
        var body = overworld ? Blocks.SANDSTONE.defaultBlockState() : material(level);
        int phaseX = (int) (hash(level.getSeed()) & 63), phaseZ = (int) ((hash(level.getSeed()) >>> 8) & 63);
        var pos = new BlockPos.MutableBlockPos();
        for (int x = chunk.getPos().getMinBlockX(); x <= chunk.getPos().getMaxBlockX(); x++) {
            for (int z = chunk.getPos().getMinBlockZ(); z <= chunk.getPos().getMaxBlockZ(); z++) {
                int u = Math.floorMod(x + phaseX, GRID_PERIOD), v = Math.floorMod(z + phaseZ, GRID_PERIOD);
                int edge = Math.min(Math.min(u, 63 - u), Math.min(v, 63 - v));
                int diagonal = Math.min(Math.abs(u - v), Math.abs(u + v - 63));
                boolean channel = edge == 0 || diagonal <= 1;
                int distance = Math.min(edge, diagonal / 2);
                int a = u & 15, b = v & 15;
                int nested = Math.min(Math.min(a, 15 - a), Math.min(b, 15 - b)) / 2 * 2;
                int fine = (u & 3) == 0 || (v & 3) == 0 ? -10 : 3;
                int top = channel ? water : Math.min(ceiling - 25, floor + 18 + distance / 2 * 6 + nested + fine);
                for (int y = bottom; y <= top; y++) {
                    BlockState state = y == bottom ? Blocks.BEDROCK.defaultBlockState() : body;
                    if (channel && y == top - 1) state = Blocks.DARK_PRISMARINE.defaultBlockState();
                    if (y == top) state = channel
                            ? (overworld ? Blocks.WATER.defaultBlockState() : Blocks.CYAN_TERRACOTTA.defaultBlockState())
                            : (overworld ? Blocks.GRASS_BLOCK.defaultBlockState() : body);
                    else if (!channel && overworld && y >= top - 2) state = Blocks.DIRT.defaultBlockState();
                    write(chunk, pos, x, y, z, state);
                }
            }
        }
    }

    private static BlockState material(ServerLevel level) {
        return level.dimension().equals(Level.NETHER) ? Blocks.NETHERRACK.defaultBlockState()
                : level.dimension().equals(Level.END) ? Blocks.END_STONE.defaultBlockState() : Blocks.STONE.defaultBlockState();
    }

    private static void write(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int x, int y, int z, BlockState state) {
        if (y < chunk.getMinY() || y >= chunk.getMinY() + chunk.getHeight()
                || (x >> 4) != chunk.getPos().x || (z >> 4) != chunk.getPos().z) return;
        chunk.setBlockState(pos.set(x, y, z), state);
    }
}

package dodo.dodosmpplugin.antixray;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import java.lang.ref.WeakReference;
import java.util.BitSet;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;

/** Small shared terrain-height cache; never loads chunks or performs sight rays. */
public final class SurfaceProfiles {
    public static final int NONE = 0, FULL = 1, MIXED = 2;
    private static final int SKIN = 1;
    private static final int CACHE_SIZE = 512;
    private static final Direction[] SIDES = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
    private static long nextRevision;
    private static final Map<ServerLevel, Long2ObjectLinkedOpenHashMap<Raw>> CACHE = new IdentityHashMap<>();

    private SurfaceProfiles() {}

    public static void clear() { CACHE.clear(); }

    public static void changed(ServerLevel level, BlockPos pos, BlockState before, BlockState after) {
        if (!terrain(before) && !terrain(after) && ClientWorldView.traversable(before) == ClientWorldView.traversable(after)) return;
        var cache = CACHE.get(level);
        if (cache != null) cache.remove(net.minecraft.world.level.ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
    }

    public static Mask create(ServerLevel level, LevelChunk chunk) {
        Raw center = raw(level, chunk);
        Skin skin = exterior(level, chunk, center);
        if (skin.mask == null) {
            int[] below = new int[256];
            for (int col = 0; col < 256; col++) below[col] = Math.max(level.getMinY(), center.top[col] - SKIN + 1);
            skin.mask = new Mask(level, below, center.bottom, skin.exposed);
        }
        return skin.mask;
    }

    /** One lateral exterior layer; it never floods into a cave or lowers a whole column. */
    private static Skin exterior(ServerLevel level, LevelChunk chunk, Raw center) {
        LevelChunk[] adjacent = new LevelChunk[4]; Raw[] heights = new Raw[4]; long[] revisions = new long[4];
        for (int face = 0; face < 4; face++) {
            Direction side = SIDES[face];
            LevelChunk neighbor = level.getChunkSource().getChunkNow(chunk.getPos().x + side.getStepX(), chunk.getPos().z + side.getStepZ());
            adjacent[face] = neighbor;
            if (neighbor != null) { heights[face] = raw(level, neighbor); revisions[face] = heights[face].revision; }
        }
        if (center.skin != null && Arrays.equals(center.skin.neighbors, revisions)) return center.skin;
        BitSet[] exposed = new BitSet[level.getSectionsCount()];
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int column = z * 16 + x, minTop = center.top[column], maxBottom = center.bottom[column];
            for (int face = 0; face < 4; face++) {
                Direction side = SIDES[face]; int nx = x + side.getStepX(), nz = z + side.getStepZ();
                Raw neighbor = nx < 0 || nx > 15 || nz < 0 || nz > 15 ? heights[face] : center;
                if (neighbor == null) continue;
                int next = ((nz & 15) << 4) | (nx & 15);
                minTop = Math.min(minTop, neighbor.top[next]); maxBottom = Math.max(maxBottom, neighbor.bottom[next]);
            }
            int upperStart = Math.max(center.bottom[column], minTop);
            int lowerEnd = Math.min(Math.min(center.top[column], maxBottom), upperStart);
            expose(level, chunk, center, adjacent, heights, exposed, x, z, center.bottom[column], lowerEnd);
            expose(level, chunk, center, adjacent, heights, exposed, x, z, upperStart, center.top[column]);
        }
        center.skin = new Skin(revisions, exposed);
        return center.skin;
    }

    private static void expose(ServerLevel level, LevelChunk chunk, Raw center, LevelChunk[] adjacent, Raw[] heights,
                               BitSet[] exposed, int x, int z, int begin, int end) {
        for (int y = begin; y < end; y++) for (int face = 0; face < 4; face++) {
            Direction side = SIDES[face]; int nx = x + side.getStepX(), nz = z + side.getStepZ();
            boolean border = nx < 0 || nx > 15 || nz < 0 || nz > 15;
            Raw neighbor = border ? heights[face] : center;
            if (neighbor == null) continue;
            int next = ((nz & 15) << 4) | (nx & 15);
            if (y >= neighbor.bottom[next] && y < neighbor.top[next]) continue;
            LevelChunk source = border ? adjacent[face] : chunk;
            if (!ClientWorldView.traversable(state(source, level, nx & 15, y, nz & 15))) continue;
            int section = level.getSectionIndex(y);
            if (exposed[section] == null) exposed[section] = new BitSet(4096);
            exposed[section].set(((y & 15) << 8) | (z << 4) | x);
            break;
        }
    }

    private static Raw raw(ServerLevel level, LevelChunk chunk) {
        var cache = CACHE.computeIfAbsent(level, key -> new Long2ObjectLinkedOpenHashMap<>());
        long key = chunk.getPos().toLong();
        Raw found = cache.getAndMoveToLast(key);
        if (found != null && found.owner.get() == chunk) return found;
        int[] top = new int[256], bottom = new int[256];
        boolean[] terrainSections = new boolean[level.getSectionsCount()];
        for (int section = 0; section < terrainSections.length; section++) {
            terrainSections[section] = chunk.getSection(section).getStates().maybeHas(SurfaceProfiles::terrain);
        }
        boolean floating = !level.dimensionType().hasCeiling()
                && (!level.dimensionType().hasSkyLight() || chunk.getSection(0).hasOnlyAir());
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int y = Math.min(level.getMaxY() - 1, chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z));
            while (y >= level.getMinY()) {
                if (!terrainSections[level.getSectionIndex(y)]) { y = (y & ~15) - 1; continue; }
                BlockState candidate = state(chunk, level, x, y, z);
                if (ice(candidate)) {
                    int under = y - 1;
                    while (under >= level.getMinY() && ice(state(chunk, level, x, under, z))) under--;
                    if (under >= level.getMinY() && state(chunk, level, x, under, z).getFluidState().is(FluidTags.WATER)) {
                        y = under; // Floating ice is a water surface, not the seabed.
                        continue;
                    }
                }
                if (terrain(candidate)) break;
                y--;
            }
            top[z * 16 + x] = y;
            int low = level.getMinY();
            if (floating) {
                while (low <= y && !terrain(state(chunk, level, x, low, z))) {
                    if (!terrainSections[level.getSectionIndex(low)]) low = (low & ~15) + 16;
                    else low++;
                }
                low += SKIN;
            }
            bottom[z * 16 + x] = low;
        }
        Raw result = new Raw(new WeakReference<>(chunk), top, bottom, ++nextRevision);
        cache.putAndMoveToLast(key, result);
        while (cache.size() > CACHE_SIZE) cache.removeFirst();
        return result;
    }

    private static BlockState state(LevelChunk chunk, ServerLevel level, int x, int y, int z) {
        return chunk.getSection(level.getSectionIndex(y)).getBlockState(x, y & 15, z);
    }

    static boolean terrain(BlockState state) {
        if (state.isAir()) return false;
        return state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER)
                || state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA)
                || state.is(BlockTags.SNOW) || state.is(BlockTags.NYLIUM)
                || state.is(Blocks.BEDROCK) || state.is(Blocks.GRAVEL) || state.is(Blocks.CLAY)
                || state.is(Blocks.MUD) || state.is(Blocks.END_STONE) || state.is(Blocks.SOUL_SAND)
                || state.is(Blocks.SOUL_SOIL) || state.is(Blocks.ICE) || state.is(Blocks.PACKED_ICE)
                || state.is(Blocks.BLUE_ICE) || state.is(Blocks.MAGMA_BLOCK);
    }

    private static boolean ice(BlockState state) {
        return state.is(Blocks.ICE) || state.is(Blocks.PACKED_ICE) || state.is(Blocks.BLUE_ICE) || state.is(Blocks.FROSTED_ICE);
    }

    private static final class Raw {
        final WeakReference<LevelChunk> owner;
        final int[] top, bottom;
        final long revision;
        Skin skin;
        Raw(WeakReference<LevelChunk> owner, int[] top, int[] bottom, long revision) {
            this.owner = owner; this.top = top; this.bottom = bottom; this.revision = revision;
        }
    }
    private static final class Skin {
        final long[] neighbors;
        final BitSet[] exposed;
        Mask mask;
        Skin(long[] neighbors, BitSet[] exposed) { this.neighbors = neighbors; this.exposed = exposed; }
    }

    public static final class Mask {
        private final int[] below, bottom;
        private final byte[] sections;
        private final BitSet[] exposed;
        private final BitSet[] visible;
        private final int minSectionY;
        final BitSet lightSections = new BitSet();

        Mask(ServerLevel level, int[] below, int[] bottom, BitSet[] exposed) {
            this.below = below;
            this.bottom = bottom;
            this.exposed = exposed;
            visible = new BitSet[exposed.length];
            minSectionY = level.getMinSectionY();
            sections = new byte[level.getSectionsCount()];
            for (int s = 0; s < sections.length; s++) {
                int y = level.getSectionYFromSectionIndex(s) << 4;
                int hidden = 0;
                for (int col = 0; col < 256; col++) hidden += Math.max(0, Math.min(below[col], y + 16) - Math.max(bottom[col], y));
                if (exposed[s] != null) hidden -= exposed[s].cardinality();
                sections[s] = (byte) (hidden == 4096 ? FULL : hidden > 0 ? MIXED : NONE);
                if (hidden > 0) lightSections.set(s + 1);
            }
        }

        public boolean contains(int x, int y, int z) {
            int column = ((z & 15) << 4) | (x & 15);
            return y >= bottom[column] && y < below[column] && !exterior(x, y, z);
        }

        public boolean exterior(int x, int y, int z) {
            int section = (y >> 4) - minSectionY;
            return section >= 0 && section < exposed.length && exposed[section] != null
                    && exposed[section].get(((y & 15) << 8) | ((z & 15) << 4) | (x & 15));
        }

        /** Read-only sparse exterior cells, shared by block and light serialization. */
        BitSet visibleCells(int section) {
            if (visible[section] != null) return visible[section];
            if (sections[section] == FULL) return visible[section] = new BitSet();
            BitSet result = exposed[section] == null ? new BitSet() : (BitSet) exposed[section].clone();
            int y0 = (section + minSectionY) << 4, end = y0 + 16;
            for (int col = 0; col < 256; col++) {
                for (int y = y0; y < Math.min(end, bottom[col]); y++) result.set(((y & 15) << 8) | col);
                for (int y = Math.max(y0, below[col]); y < end; y++) result.set(((y & 15) << 8) | col);
            }
            visible[section] = result;
            return result;
        }

        public int section(int index) { return sections[index]; }
        int ceiling(int x, int z) { return below[((z & 15) << 4) | (x & 15)]; }
        boolean sameAs(Mask other) {
            return this == other || Arrays.equals(below, other.below) && Arrays.equals(bottom, other.bottom) && Arrays.equals(exposed, other.exposed);
        }
    }
}

package dodo.dodosmpplugin.antixray;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.core.BlockPos;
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
    private static final Map<ServerLevel, Long2ObjectLinkedOpenHashMap<Raw>> CACHE = new IdentityHashMap<>();

    private SurfaceProfiles() {}

    public static void clear() { CACHE.clear(); }

    public static void changed(ServerLevel level, BlockPos pos, BlockState before, BlockState after) {
        if (!terrain(before) && !terrain(after)) return;
        var cache = CACHE.get(level);
        if (cache != null) cache.remove(net.minecraft.world.level.ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
    }

    public static Mask create(ServerLevel level, LevelChunk chunk) {
        Raw[] neighborhood = new Raw[9];
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            LevelChunk neighbor = dx == 0 && dz == 0 ? chunk
                    : level.getChunkSource().getChunkNow(chunk.getPos().x + dx, chunk.getPos().z + dz);
            if (neighbor != null) neighborhood[(dz + 1) * 3 + dx + 1] = raw(level, neighbor);
        }
        Raw center = neighborhood[4];
        int[] below = new int[256], bottom = center.bottom.clone();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int height = center.top[z * 16 + x];
            // Neighboring heights preserve exposed cliff faces and overhang edges.
            for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) {
                int nx = x + dx, nz = z + dz;
                Raw neighbor = neighborhood[((nz >> 4) + 1) * 3 + (nx >> 4) + 1];
                if (neighbor != null) height = Math.min(height, neighbor.top[(nz & 15) * 16 + (nx & 15)]);
            }
            below[z * 16 + x] = Math.max(level.getMinY(), height - SKIN + 1);
        }
        return new Mask(level, below, bottom);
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
        Raw result = new Raw(new WeakReference<>(chunk), top, bottom);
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

    private record Raw(WeakReference<LevelChunk> owner, int[] top, int[] bottom) {}

    public static final class Mask {
        private final int[] below, bottom;
        private final byte[] sections;
        final BitSet lightSections = new BitSet();

        Mask(ServerLevel level, int[] below, int[] bottom) {
            this.below = below;
            this.bottom = bottom;
            sections = new byte[level.getSectionsCount()];
            for (int s = 0; s < sections.length; s++) {
                int y = level.getSectionYFromSectionIndex(s) << 4;
                boolean any = false, all = true;
                for (int col = 0; col < 256; col++) {
                    any |= bottom[col] < below[col] && below[col] > y && bottom[col] < y + 16;
                    all &= bottom[col] <= y && below[col] >= y + 16;
                }
                sections[s] = (byte) (all ? FULL : any ? MIXED : NONE);
                if (any) lightSections.set(s + 1);
            }
        }

        public boolean contains(int x, int y, int z) {
            int column = ((z & 15) << 4) | (x & 15);
            return y >= bottom[column] && y < below[column];
        }

        public int section(int index) { return sections[index]; }
        int ceiling(int x, int z) { return below[((z & 15) << 4) | (x & 15)]; }
        boolean sameAs(Mask other) { return Arrays.equals(below, other.below) && Arrays.equals(bottom, other.bottom); }
    }
}

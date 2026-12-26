package dodo.dodosmpplugin.antixray;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.lang.ref.WeakReference;
import java.util.IdentityHashMap;
import java.util.Map;

/** Vanilla-style 6-face connectivity for complete 16x16x16 sections. */
public final class SectionVisibility {
    public static final int ALL_FACES = 63;
    private static final long ALL_CONNECTIONS = (1L << 36) - 1;
    private static final SectionVisibility OPEN = new SectionVisibility(ALL_CONNECTIONS, true);
    private static final SectionVisibility CLOSED = new SectionVisibility(0, false);
    private static final int MAX_CACHE = 2_048;
    private static final Map<ServerLevel, Long2ObjectLinkedOpenHashMap<Cached>> CACHE = new IdentityHashMap<>();
    private static final ThreadLocal<Workspace> WORK = ThreadLocal.withInitial(Workspace::new);
    private static long mixedBuilds;
    private final long connections;
    private final boolean allOpen;

    private SectionVisibility(long connections, boolean allOpen) { this.connections = connections; this.allOpen = allOpen; }
    public static void clear() { CACHE.clear(); }
    public static void changed(ServerLevel level, long section) {
        var cache = CACHE.get(level);
        if (cache != null) cache.remove(section);
    }

    public static SectionVisibility get(ServerLevel level, SectionPos pos, LevelChunkSection section) {
        var cache = CACHE.computeIfAbsent(level, key -> new Long2ObjectLinkedOpenHashMap<>());
        Cached cached = cache.getAndMoveToLast(pos.asLong());
        if (cached != null && cached.owner.get() == section) return cached.visibility;
        if (section.hasOnlyAir() || !section.getStates().maybeHas(state -> !ClientWorldView.traversable(state))) return OPEN;
        if (!section.getStates().maybeHas(ClientWorldView::traversable)) return CLOSED;
        Workspace work = WORK.get();
        mixedBuilds++;
        work.load(section);
        long connections = 0;
        for (int cell = 0; cell < 4096; cell++) if (!work.closed[cell]) {
            int faces = work.flood(cell);
            for (int face = 0; face < 6; face++) if ((faces & (1 << face)) != 0) connections |= (long) faces << (face * 6);
        }
        var result = new SectionVisibility(connections, false);
        cache.putAndMoveToLast(pos.asLong(), new Cached(new WeakReference<>(section), result));
        while (cache.size() > MAX_CACHE) cache.removeFirst();
        return result;
    }

    public int fromFace(int face) { return (int) (connections >> (face * 6)) & ALL_FACES; }
    static long mixedBuilds() { return mixedBuilds; }

    public int fromCamera(LevelChunkSection section, int localCell) {
        if (allOpen) return ALL_FACES;
        if (connections == 0) return 0;
        Workspace work = WORK.get();
        work.load(section);
        return work.closed[localCell] ? 0 : work.flood(localCell);
    }

    private record Cached(WeakReference<LevelChunkSection> owner, SectionVisibility visibility) {}
    private static final class Workspace {
        final boolean[] closed = new boolean[4096];
        final int[] queue = new int[4096];
        void load(LevelChunkSection section) {
            for (int i = 0; i < 4096; i++) closed[i] = !ClientWorldView.traversable(section.getBlockState(i & 15, i >> 8, (i >> 4) & 15));
        }
        int flood(int start) {
            int head = 0, tail = 1, faces = 0;
            queue[0] = start; closed[start] = true;
            while (head < tail) {
                int cell = queue[head++], x = cell & 15, y = cell >> 8, z = (cell >> 4) & 15;
                if (x == 0) faces |= 1 << Direction.WEST.ordinal(); else if (!closed[cell - 1]) { closed[cell - 1] = true; queue[tail++] = cell - 1; }
                if (x == 15) faces |= 1 << Direction.EAST.ordinal(); else if (!closed[cell + 1]) { closed[cell + 1] = true; queue[tail++] = cell + 1; }
                if (y == 0) faces |= 1 << Direction.DOWN.ordinal(); else if (!closed[cell - 256]) { closed[cell - 256] = true; queue[tail++] = cell - 256; }
                if (y == 15) faces |= 1 << Direction.UP.ordinal(); else if (!closed[cell + 256]) { closed[cell + 256] = true; queue[tail++] = cell + 256; }
                if (z == 0) faces |= 1 << Direction.NORTH.ordinal(); else if (!closed[cell - 16]) { closed[cell - 16] = true; queue[tail++] = cell - 16; }
                if (z == 15) faces |= 1 << Direction.SOUTH.ordinal(); else if (!closed[cell + 16]) { closed[cell + 16] = true; queue[tail++] = cell + 16; }
            }
            return faces;
        }
    }
}

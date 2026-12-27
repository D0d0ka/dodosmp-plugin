package dodo.dodosmpplugin.antixray;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.Map;

/** Cached exact air components inside a 16-cube. Face positions must match across cubes. */
public final class SectionVisibility {
    public static final int ALL_FACES = 63;
    private static final SectionVisibility OPEN = new SectionVisibility(null, null, null, new byte[]{0, 63});
    private static final SectionVisibility CLOSED = new SectionVisibility(null, null, null, new byte[]{0});
    private static final int MAX_CACHE = 1_024;
    private static final Map<ServerLevel, Long2ObjectLinkedOpenHashMap<Cached>> CACHE = new IdentityHashMap<>();
    private static final ThreadLocal<Workspace> WORK = ThreadLocal.withInitial(Workspace::new);
    private static long mixedBuilds;
    private final short[] labels, cells;
    private final int[] offsets;
    private final byte[] faces;

    private SectionVisibility(short[] labels, short[] cells, int[] offsets, byte[] faces) {
        this.labels = labels; this.cells = cells; this.offsets = offsets; this.faces = faces;
    }
    public static void clear() { CACHE.clear(); }
    public static void changed(ServerLevel level, long section) {
        var cache = CACHE.get(level);
        if (cache != null) cache.remove(section);
    }

    public static SectionVisibility get(ServerLevel level, SectionPos pos, LevelChunkSection section) {
        var cache = CACHE.computeIfAbsent(level, key -> new Long2ObjectLinkedOpenHashMap<>());
        Cached cached = cache.getAndMoveToLast(pos.asLong());
        if (cached != null && cached.owner.get() == section && cached.revision == ((SectionRevision) section).dodo$revision()) return cached.visibility;
        if (section.hasOnlyAir() || !section.getStates().maybeHas(state -> !ClientWorldView.traversable(state))) return OPEN;
        if (!section.getStates().maybeHas(ClientWorldView::traversable)) return CLOSED;
        Workspace work = WORK.get();
        work.load(section); mixedBuilds++;
        short[] labels = new short[4096], cells = work.cells;
        int[] offsets = work.offsets; byte[] faces = work.faces;
        int components = 0, count = 0;
        for (int cell = 0; cell < 4096; cell++) if (!work.closed[cell]) {
            int component = ++components;
            offsets[component] = count;
            faces[component] = (byte) work.flood(cell);
            for (int i = 0; i < work.size; i++) {
                int member = work.queue[i];
                labels[member] = (short) component; cells[count++] = (short) member;
            }
        }
        offsets[components + 1] = count;
        var result = new SectionVisibility(labels, Arrays.copyOf(cells, count),
                Arrays.copyOf(offsets, components + 2), Arrays.copyOf(faces, components + 1));
        cache.putAndMoveToLast(pos.asLong(), new Cached(new WeakReference<>(section), ((SectionRevision) section).dodo$revision(), result));
        while (cache.size() > MAX_CACHE) cache.removeFirst();
        return result;
    }

    public int component(int cell) { return this == OPEN ? 1 : this == CLOSED ? 0 : labels[cell] & 65535; }
    public int faces(int component) { return faces[component]; }
    public boolean allOpen() { return this == OPEN; }
    static long mixedBuilds() { return mixedBuilds; }

    /** Add one connected air space and its single-block wall skin, never other components. */
    public void reveal(int component, BitSet open, BitSet visible) {
        if (component == 0) return;
        if (this == OPEN) { open.set(0, 4096); visible.set(0, 4096); return; }
        for (int i = offsets[component]; i < offsets[component + 1]; i++) {
            int cell = cells[i] & 65535, x = cell & 15, y = cell >> 8, z = (cell >> 4) & 15;
            open.set(cell); visible.set(cell);
            if (x != 0) visible.set(cell - 1);
            if (x != 15) visible.set(cell + 1);
            if (y != 0) visible.set(cell - 256);
            if (y != 15) visible.set(cell + 256);
            if (z != 0) visible.set(cell - 16);
            if (z != 15) visible.set(cell + 16);
        }
    }

    /** Slot coordinates are identical on opposing faces, including all three axes. */
    public static int faceCell(Direction face, int slot) {
        return switch (face) {
            case DOWN -> slot;
            case UP -> 3840 | slot;
            case NORTH -> ((slot >> 4) << 8) | (slot & 15);
            case SOUTH -> ((slot >> 4) << 8) | 240 | (slot & 15);
            case WEST -> ((slot >> 4) << 8) | ((slot & 15) << 4);
            case EAST -> ((slot >> 4) << 8) | ((slot & 15) << 4) | 15;
        };
    }

    private record Cached(WeakReference<LevelChunkSection> owner, long revision, SectionVisibility visibility) {}
    private static final class Workspace {
        final boolean[] closed = new boolean[4096];
        final int[] queue = new int[4096];
        final short[] cells = new short[4096];
        final int[] offsets = new int[4098];
        final byte[] faces = new byte[4097];
        int size;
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
            size = tail; return faces;
        }
    }
}

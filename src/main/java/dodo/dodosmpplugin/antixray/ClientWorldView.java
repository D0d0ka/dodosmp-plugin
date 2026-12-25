package dodo.dodosmpplugin.antixray;

import dodo.dodosmpplugin.feature.AntiXrayFeature;
import dodo.dodosmpplugin.mixin.AntiXrayBlockEntityInfoAccessor;
import dodo.dodosmpplugin.mixin.AntiXrayChunkDataAccessor;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;

/** Player-private, incremental world view. Light packets NEVER perform visibility queries. */
public final class ClientWorldView {
    private static final byte[] DARK = new byte[2048];
    private static final byte[] SKY = new byte[2048];
    static { Arrays.fill(SKY, (byte) 0xff); }
    private static final int SLICE_CELLS = 256;
    private final ServerPlayer player;
    private final ServerLevel level;
    private final PalettedContainerFactory factory;
    private final WaypointVisibility waypoints;
    private final VisibilityBudget budget = AntiXrayFeature.blockBudget();
    private final BitSet allLightSections = new BitSet();
    private final Long2ObjectOpenHashMap<ChunkView> chunks = new Long2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<EntitySight> entities = new Int2ObjectOpenHashMap<>();
    private final LongLinkedOpenHashSet urgent = new LongLinkedOpenHashSet();
    private final LongLinkedOpenHashSet background = new LongLinkedOpenHashSet();
    private final LongLinkedOpenHashSet resend = new LongLinkedOpenHashSet();
    private final LevelChunkSection[] covers;
    private PlayerVisibility sight;
    private PlayerVisibility entitySight;
    private Vec3 eye;
    private long epoch;
    private boolean rescan;
    private boolean sending;
    private boolean wasEnabled = AntiXrayFeature.enabled();
    private SectionWork work;
    private int completed;
    private int minChunkX = Integer.MAX_VALUE, minChunkZ = Integer.MAX_VALUE;
    private int maxChunkX = Integer.MIN_VALUE, maxChunkZ = Integer.MIN_VALUE;
    private boolean boundsDirty;

    public ClientWorldView(ServerPlayer player) {
        this.player = player;
        level = player.level();
        factory = PalettedContainerFactory.create(level.registryAccess());
        waypoints = new WaypointVisibility(player);
        allLightSections.set(0, level.getSectionsCount() + 2);
        covers = new LevelChunkSection[level.getSectionsCount()];
        for (int section = 0; section < covers.length; section++) {
            int baseY = level.getSectionYFromSectionIndex(section) << 4;
            var states = new PalettedContainer<>(PlayerVisibility.cover(baseY, level.getMinY()), factory.blockStatesStrategy());
            for (int y = 1; y < 16; y++) {
                BlockState state = PlayerVisibility.cover(baseY + y, level.getMinY());
                if (state != PlayerVisibility.cover(baseY, level.getMinY())) {
                    for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) states.set(x, y, z, state);
                }
            }
            covers[section] = new LevelChunkSection(states, factory.createForBiomes());
        }
        syncEye();
    }

    public ServerLevel level() { return level; }
    public boolean hasPendingWork() { return work != null || !urgent.isEmpty() || !background.isEmpty() || !resend.isEmpty() || rescan; }

    private void syncEye() {
        Vec3 current = player.getCamera().getEyePosition();
        if (!current.equals(eye)) {
            eye = current;
            invalidate();
        }
    }

    private void invalidate() {
        epoch++;
        sight = null;
        entitySight = null;
        rescan = true;
    }

    public void worldChanged(BlockPos pos, boolean geometryChanged) {
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        int eyeX = (int) Math.floor(player.getCamera().getX()) >> 4;
        int eyeZ = (int) Math.floor(player.getCamera().getZ()) >> 4;
        // Include intermediate chunks as well: a wall between the camera and a
        // received chunk can change before that wall's own packet arrives.
        if (cx >= Math.min(minChunkX, eyeX) && cx <= Math.max(maxChunkX, eyeX)
                && cz >= Math.min(minChunkZ, eyeZ) && cz <= Math.max(maxChunkZ, eyeZ)) {
            if (geometryChanged) invalidate();
            dirty(pos);
        } else if (geometryChanged) {
            // Entities can be checked before their first chunk is received.
            entities.clear();
            entitySight = null;
        }
    }

    private PlayerVisibility sight() {
        if (sight == null) sight = new PlayerVisibility(player, budget);
        return sight;
    }

    private PlayerVisibility.Result query(BlockPos pos) {
        syncEye();
        if (!budget.start(Long.MAX_VALUE)) return PlayerVisibility.Result.DEFERRED;
        try { return sight().queryBlock(pos.getX(), pos.getY(), pos.getZ()); }
        finally { budget.finish(); }
    }

    public boolean canSeeEntity(Entity entity) {
        syncEye();
        EntitySight cached = entities.get(entity.getId());
        AABB box = entity.getBoundingBox();
        if (cached != null && cached.epoch == epoch && cached.box.equals(box)
                && cached.until >= level.getGameTime()) return cached.visible;
        VisibilityBudget entityBudget = AntiXrayFeature.entityBudget();
        if (!entityBudget.start(Long.MAX_VALUE)) return false;
        try {
            if (entitySight == null) entitySight = new PlayerVisibility(player, entityBudget);
            var result = entitySight.queryEntity(entity);
            if (result != PlayerVisibility.Result.DEFERRED) {
                if (entities.size() >= 2_048) entities.clear();
                entities.put(entity.getId(), new EntitySight(box, epoch, level.getGameTime() + 20, result == PlayerVisibility.Result.VISIBLE));
            }
            return result == PlayerVisibility.Result.VISIBLE;
        } finally { entityBudget.finish(); }
    }

    public Packet<?> filter(Packet<?> packet) {
        if (sending) return packet;
        if (packet instanceof ClientboundForgetLevelChunkPacket forget) {
            long key = forget.pos().toLong();
            chunks.remove(key);
            boundsDirty = true;
            resend.remove(key);
            urgent.removeIf(section -> SectionPos.sectionToChunk(section) == key);
            background.removeIf(section -> SectionPos.sectionToChunk(section) == key);
            if (work != null && work.section.chunk().toLong() == key) work = null;
            invalidate();
            return packet;
        }
        if (packet instanceof ClientboundLevelChunkWithLightPacket chunk) {
            if (!AntiXrayFeature.enabled()) {
                chunks.put(ChunkPos.asLong(chunk.getX(), chunk.getZ()), new ChunkView());
                includeBounds(chunk.getX(), chunk.getZ());
                return packet;
            }
            return maskChunk(chunk);
        }
        if (packet instanceof ClientboundBundlePacket bundle) {
            List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
            for (var child : bundle.subPackets()) {
                Packet<?> filtered = filter(child);
                if (filtered != null) packets.add(gamePacket(filtered));
            }
            return packets.isEmpty() ? null : new ClientboundBundlePacket(packets);
        }
        if (packet instanceof ClientboundTrackedWaypointPacket waypoint) return waypoints.filter(waypoint);
        if (!AntiXrayFeature.enabled()) return packet;
        if (packet instanceof ClientboundBlockUpdatePacket update) {
            dirty(update.getPos());
            BlockState state = maskUpdate(update.getPos(), update.getBlockState());
            return state == null ? null : new ClientboundBlockUpdatePacket(update.getPos(), state);
        }
        if (packet instanceof ClientboundSectionBlocksUpdatePacket update) {
            SectionPos[] section = new SectionPos[1];
            var changed = new ShortOpenHashSet();
            var states = new LevelChunkSection(factory);
            update.runUpdates((pos, actual) -> {
                if (section[0] == null) section[0] = SectionPos.of(pos);
                dirty(pos);
                BlockState state = maskUpdate(pos, actual);
                if (state != null) {
                    changed.add(SectionPos.sectionRelativePos(pos));
                    states.setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state, false);
                }
            });
            return changed.isEmpty() ? null : new ClientboundSectionBlocksUpdatePacket(section[0], changed, states);
        }
        if (packet instanceof ClientboundBlockEntityDataPacket update) return visibleTag(update.getPos()) ? packet : null;
        if (packet instanceof ClientboundBlockEventPacket event) return visible(event.getPos()) ? packet : null;
        if (packet instanceof ClientboundBlockDestructionPacket destruction) return visible(destruction.getPos()) ? packet : null;
        if (packet instanceof ClientboundLevelEventPacket event && event.getType() == 2001) return visible(event.getPos()) ? packet : null;
        if (packet instanceof ClientboundLevelParticlesPacket particles) {
            return visible(BlockPos.containing(particles.getX(), particles.getY(), particles.getZ())) ? packet : null;
        }
        if (packet instanceof ClientboundLightUpdatePacket light) {
            if (!chunks.containsKey(ChunkPos.asLong(light.getX(), light.getZ()))) return null;
            syncEye();
            var copy = new ClientboundLightUpdatePacket(new ChunkPos(light.getX(), light.getZ()), level.getLightEngine(), null, null);
            maskLight(copy.getLightData(), light.getX(), light.getZ(), allLightSections);
            BitSet changed = union(light.getLightData().getSkyYMask(), light.getLightData().getEmptySkyYMask());
            changed.or(light.getLightData().getBlockYMask()); changed.or(light.getLightData().getEmptyBlockYMask());
            for (int s = changed.nextSetBit(1); s >= 0; s = changed.nextSetBit(s + 1)) {
                long section = SectionPos.asLong(light.getX(), level.getMinSectionY() + s - 1, light.getZ());
                if (work != null && work.section.asLong() == section) { work.epoch = -1; work.rerun = true; }
                queue(section, background);
            }
            return copy;
        }
        return packet;
    }

    private Packet<?> maskChunk(ClientboundLevelChunkWithLightPacket original) {
        LevelChunk real = level.getChunkSource().getChunkNow(original.getX(), original.getZ());
        if (real == null) return null;
        syncEye();
        // New chunks can replace a cached 'not loaded' result. Keep light proofs
        // for existing chunks, but refresh world lookups and entity results.
        sight = null; entitySight = null; entities.clear();
        var known = new ChunkView();
        chunks.put(real.getPos().toLong(), known);
        includeBounds(real.getPos().x, real.getPos().z);
        var fake = new LevelChunk(level, real.getPos());
        for (int section = 0; section < covers.length; section++) {
            fake.getSections()[section] = new LevelChunkSection(covers[section].getStates().copy(), real.getSection(section).getBiomes());
        }
        // A small, bounded bootstrap keeps the player's immediate surroundings
        // usable. The rest starts as safe cover and is revealed incrementally.
        if (budget.start(Long.MAX_VALUE)) {
            try {
                int px = (int) Math.floor(eye.x), py = (int) Math.floor(eye.y), pz = (int) Math.floor(eye.z);
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
                bootstrap: for (int y = py - 2; y <= py + 2; y++) {
                    if (level.isOutsideBuildHeight(y)) continue;
                    for (int z = pz - 2; z <= pz + 2; z++) for (int x = px - 2; x <= px + 2; x++) {
                        if ((x >> 4) != original.getX() || (z >> 4) != original.getZ()) continue;
                        if (!budget.cell()) break bootstrap;
                        var result = sight().queryBlock(x, y, z);
                        if (result == PlayerVisibility.Result.DEFERRED) break bootstrap;
                        if (result != PlayerVisibility.Result.VISIBLE) continue;
                        int index = index(x & 15, y, z & 15);
                        lightBits(known).set(index);
                        BlockState actual = real.getBlockState(pos.set(x, y, z));
                        if (actual != PlayerVisibility.cover(y, level.getMinY())) {
                            known.blocks.set(index);
                            fake.getSection(level.getSectionIndex(y)).setBlockState(x & 15, y & 15, z & 15, actual, false);
                        }
                    }
                }
            } finally { budget.finish(); }
        }
        EnumSet<Heightmap.Types> heightmaps = EnumSet.noneOf(Heightmap.Types.class);
        for (Heightmap.Types type : Heightmap.Types.values()) if (type.sendToClient()) heightmaps.add(type);
        Heightmap.primeHeightmaps(fake, heightmaps);
        var packet = new ClientboundLevelChunkWithLightPacket(fake, level.getLightEngine(), null, null);
        var tags = ((AntiXrayChunkDataAccessor) packet.getChunkData()).dodo$getBlockEntities();
        for (Object tag : ((AntiXrayChunkDataAccessor) original.getChunkData()).dodo$getBlockEntities()) {
            var info = (AntiXrayBlockEntityInfoAccessor) tag;
            int x = (info.dodo$getPackedXZ() >> 4) & 15, z = info.dodo$getPackedXZ() & 15, y = info.dodo$getY();
            if (!level.isOutsideBuildHeight(y) && known.blocks.get(index(x, y, z))) tags.add(tag);
        }
        maskLight(packet.getLightData(), original.getX(), original.getZ(), allLightSections);
        queueChunk(real.getPos(), background);
        return packet;
    }

    private BlockState maskUpdate(BlockPos pos, BlockState actual) {
        ChunkView known = chunks.get(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
        if (known == null || level.isOutsideBuildHeight(pos)) return null;
        BlockState cover = PlayerVisibility.cover(pos.getY(), level.getMinY());
        // Identical cover carries no hidden block information. Its lighting can
        // be resolved by the queued job, without a ray for every air/stone update.
        boolean visible = actual != cover && query(pos) == PlayerVisibility.Result.VISIBLE;
        int index = index(pos.getX() & 15, pos.getY(), pos.getZ() & 15);
        known.blocks.set(index, visible && actual != cover);
        lightBits(known).set(index, visible);
        return visible ? actual : cover;
    }

    private boolean visible(BlockPos pos) {
        return chunks.containsKey(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4)) && query(pos) == PlayerVisibility.Result.VISIBLE;
    }

    private boolean visibleTag(BlockPos pos) {
        ChunkView known = chunks.get(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
        return known != null && !level.isOutsideBuildHeight(pos)
                && known.blocks.get(index(pos.getX() & 15, pos.getY(), pos.getZ() & 15)) && visible(pos);
    }

    public void prepareTick() {
        if (level != player.level()) return;
        if (boundsDirty) {
            minChunkX = minChunkZ = Integer.MAX_VALUE;
            maxChunkX = maxChunkZ = Integer.MIN_VALUE;
            for (long key : chunks.keySet()) includeBounds(ChunkPos.getX(key), ChunkPos.getZ(key));
            boundsDirty = false;
        }
        syncEye();
        waypoints.refresh(this::send);
        boolean enabled = AntiXrayFeature.enabled();
        if (wasEnabled != enabled) {
            resend.addAll(chunks.keySet());
            wasEnabled = enabled;
            invalidate();
        }
        if (!enabled || !rescan) return;
        rescan = false;
        SectionPos center = SectionPos.of(BlockPos.containing(eye));
        for (int dy = 0; dy <= 2; dy++) for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            queue(center.offset(dx, dy == 2 ? -1 : dy, dz).asLong(), urgent);
        }
        List<ChunkPos> ordered = new ArrayList<>();
        for (long key : chunks.keySet()) ordered.add(new ChunkPos(key));
        ordered.sort(Comparator.comparingDouble(pos -> pos.getMiddleBlockPosition(0).distToCenterSqr(eye.x, 0, eye.z)));
        for (ChunkPos pos : ordered) queueChunk(pos, background);
        // Once these queues drain, a stationary unchanged view does NO block scans.
    }

    public void refresh(long deadline) {
        if (level != player.level() || !budget.start(deadline)) return;
        try {
            if (!resend.isEmpty()) {
                long key = resend.removeFirstLong();
                LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key));
                if (chunk != null && chunks.containsKey(key)) player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null));
                return;
            }
            if (!AntiXrayFeature.enabled()) return;
            int checked = 0, skipped = 0;
            while (checked < SLICE_CELLS && skipped < 32 && budget.available()) {
                if (work == null) {
                    LongLinkedOpenHashSet queue = urgent.isEmpty() || completed % 4 == 3 ? background : urgent;
                    if (queue.isEmpty()) queue = urgent;
                    if (queue.isEmpty()) break;
                    long section = queue.removeFirstLong();
                    urgent.remove(section); background.remove(section);
                    work = new SectionWork(SectionPos.of(section));
                }
                int processed = refreshSlice(work, SLICE_CELLS - checked);
                checked += processed;
                if (work.cursor >= 4096) {
                    SectionWork finished = work;
                    work = null; completed++; skipped++;
                    if (finished.rerun) queue(finished.section.asLong(), urgent);
                }
                else if (processed == 0) break;
            }
        } finally { budget.finish(); }
    }

    private int refreshSlice(SectionWork job, int allowance) {
        SectionPos section = job.section;
        ChunkView known = chunks.get(section.chunk().toLong());
        LevelChunk chunk = level.getChunkSource().getChunkNow(section.x(), section.z());
        if (known == null || chunk == null || level.isOutsideBuildHeight(section.minBlockY())) { job.cursor = 4096; return 0; }
        LevelChunkSection source = chunk.getSection(level.getSectionIndex(section.minBlockY()));
        int base = index(0, section.minBlockY(), 0);
        BitSet lights = lightBits(known);
        if (job.epoch != epoch) {
            BlockState cover = PlayerVisibility.cover(section.minBlockY(), level.getMinY());
            boolean matching = cover == PlayerVisibility.cover(section.maxBlockY(), level.getMinY())
                    && !source.getStates().maybeHas(state -> state != cover);
            job.sky = level.getLightEngine().getLayerListener(LightLayer.SKY).getDataLayerData(section);
            job.block = level.getLightEngine().getLayerListener(LightLayer.BLOCK).getDataLayerData(section);
            boolean defaultLight = !cover.isAir() || ((job.block == null || job.block.isEmpty())
                    && (!level.dimensionType().hasSkyLight() || job.sky != null && job.sky.isDefinitelyFilledWith(15)
                    || job.sky == null && level.getSectionIndex(section.minBlockY()) > chunk.getHighestFilledSectionIndex()));
            if (matching && defaultLight) job.hidden = true;
            else {
                var result = sight().sectionHidden(section.minBlockX(), section.minBlockY(), section.minBlockZ());
                if (result == PlayerVisibility.Result.DEFERRED) return 0;
                job.hidden = result == PlayerVisibility.Result.HIDDEN;
            }
            job.epoch = epoch;
        }
        var changed = new ShortOpenHashSet();
        LevelChunkSection states = null;
        List<BlockEntity> tags = new ArrayList<>();
        boolean lightingChanged = false;
        int processed = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        while (job.cursor < 4096 && processed < allowance && budget.cell()) {
            if (job.hidden) {
                int next = known.blocks.nextSetBit(base + job.cursor);
                if (next < 0 || next >= base + 4096) { job.cursor = 4096; break; }
                job.cursor = next - base;
            }
            int cell = job.cursor, x = cell & 15, y = cell >> 8, z = (cell >> 4) & 15;
            int worldY = section.minBlockY() + y;
            BlockState actual = source.getBlockState(x, y, z);
            BlockState cover = PlayerVisibility.cover(worldY, level.getMinY());
            pos.set(section.minBlockX() + x, worldY, section.minBlockZ() + z);
            var result = PlayerVisibility.Result.HIDDEN;
            if (!job.hidden && (actual != cover || actual.isAir() && differentLight(job, pos, x, y, z))) {
                result = sight().queryBlock(pos.getX(), worldY, pos.getZ());
                if (result == PlayerVisibility.Result.DEFERRED) break; // Resume this exact cell next tick.
            }
            boolean visible = result == PlayerVisibility.Result.VISIBLE;
            boolean reveal = visible && actual != cover;
            int index = base + cell;
            if (lights.get(index) != visible) { lights.set(index, visible); lightingChanged = true; }
            if (known.blocks.get(index) != reveal) {
                known.blocks.set(index, reveal);
                changed.add((short) ((x << 8) | (z << 4) | y));
                if (states == null) states = new LevelChunkSection(factory);
                states.setBlockState(x, y, z, reveal ? actual : cover, false);
                if (reveal && actual.hasBlockEntity()) {
                    BlockEntity entity = chunk.getBlockEntity(pos);
                    if (entity != null) tags.add(entity);
                }
            }
            job.cursor++;
            processed++;
        }
        if (states != null) send(new ClientboundSectionBlocksUpdatePacket(section, changed, states));
        for (BlockEntity tag : tags) {
            Packet<?> update = tag.getUpdatePacket();
            send(update != null ? update : ClientboundBlockEntityDataPacket.create(tag));
        }
        if (lightingChanged || !changed.isEmpty()) {
            BitSet sections = new BitSet(); sections.set(level.getSectionIndex(section.minBlockY()) + 1);
            var light = new ClientboundLightUpdatePacket(chunk.getPos(), level.getLightEngine(), sections, sections);
            maskLight(light.getLightData(), chunk.getPos().x, chunk.getPos().z, sections);
            send(light);
        }
        return processed;
    }

    private boolean differentLight(SectionWork work, BlockPos pos, int x, int y, int z) {
        if (work.block != null && work.block.get(x, y, z) != 0) return true;
        if (!level.dimensionType().hasSkyLight()) return false;
        int actual = work.sky != null ? work.sky.get(x, y, z)
                : level.getLightEngine().getLayerListener(LightLayer.SKY).getLightValue(pos);
        return actual != (pos.getY() >= 64 ? 15 : 0);
    }

    private BitSet lightBits(ChunkView known) {
        if (known.lightEpoch != epoch) { known.lights.clear(); known.lightEpoch = epoch; }
        return known.lights;
    }

    private void send(Packet<?> packet) {
        sending = true;
        try { player.connection.send(packet); } finally { sending = false; }
    }

    private void dirty(BlockPos pos) {
        SectionPos.aroundAndAtBlockPos(pos, section -> {
            if (work != null && work.section.asLong() == section) { work.epoch = -1; work.rerun = true; }
            queue(section, urgent);
        });
    }
    private void includeBounds(int x, int z) {
        minChunkX = Math.min(minChunkX, x); maxChunkX = Math.max(maxChunkX, x);
        minChunkZ = Math.min(minChunkZ, z); maxChunkZ = Math.max(maxChunkZ, z);
    }
    private void queue(long section, LongLinkedOpenHashSet queue) {
        if (!chunks.containsKey(SectionPos.sectionToChunk(section)) || level.isOutsideBuildHeight(SectionPos.y(section) << 4)) return;
        if (work != null && work.section.asLong() == section) {
            if (work.epoch != epoch) work.rerun = true;
        } else queue.add(section);
    }
    private void queueChunk(ChunkPos chunk, LongLinkedOpenHashSet queue) {
        int eyeY = SectionPos.blockToSectionCoord(eye.y);
        eyeY = Math.max(level.getMinSectionY(), Math.min(level.getSectionYFromSectionIndex(covers.length - 1), eyeY));
        for (int distance = 0; distance < covers.length * 2; distance++) {
            int y = eyeY + (distance % 2 == 0 ? distance / 2 : -(distance + 1) / 2);
            queue(SectionPos.asLong(chunk.x, y, chunk.z), queue);
        }
    }
    private int index(int x, int y, int z) { return ((y - level.getMinY()) << 8) | (z << 4) | x; }

    private void maskLight(ClientboundLightUpdatePacketData data, int cx, int cz, BitSet requested) {
        ChunkView chunk = chunks.get(ChunkPos.asLong(cx, cz));
        BitSet visible = chunk != null && chunk.lightEpoch == epoch ? chunk.lights : null;
        maskLayer(data.getSkyYMask(), data.getEmptySkyYMask(), data.getSkyUpdates(), visible, true, cx, cz, requested);
        maskLayer(data.getBlockYMask(), data.getEmptyBlockYMask(), data.getBlockUpdates(), visible, false, cx, cz, requested);
    }

    private void maskLayer(BitSet present, BitSet empty, List<byte[]> updates, BitSet visible,
                           boolean sky, int cx, int cz, BitSet requested) {
        BitSet included = union(present, empty); included.or(requested);
        List<byte[]> result = new ArrayList<>();
        int sourceIndex = 0;
        for (int section = included.nextSetBit(0); section >= 0; section = included.nextSetBit(section + 1)) {
            byte[] source = present.get(section) ? updates.get(sourceIndex++) : null;
            boolean wasEmpty = empty.get(section);
            int y = (level.getMinSectionY() - 1 + section) << 4;
            byte[] fallback = sky && y >= 64 && level.dimensionType().hasSkyLight() ? SKY : DARK;
            byte[] masked = fallback;
            int base = (section - 1) << 12;
            boolean differences = source != null ? !Arrays.equals(source, fallback)
                    : !sky || wasEmpty ? fallback != DARK : true;
            if (differences && visible != null && section > 0 && section <= covers.length) {
                for (int bit = visible.nextSetBit(base); bit >= base && bit < base + 4096; bit = visible.nextSetBit(bit + 1)) {
                    int cell = bit - base, shift = (cell & 1) * 4;
                    int actual;
                    if (source != null) actual = ((source[cell >> 1] & 255) >> shift) & 15;
                    else if (sky && !wasEmpty) actual = level.getLightEngine().getLayerListener(LightLayer.SKY).getLightValue(
                            new BlockPos((cx << 4) + (cell & 15), y + (cell >> 8), (cz << 4) + ((cell >> 4) & 15)));
                    else actual = 0;
                    int prior = ((masked[cell >> 1] & 255) >> shift) & 15;
                    if (actual != prior) {
                        if (masked == fallback) masked = fallback.clone();
                        masked[cell >> 1] = (byte) ((masked[cell >> 1] & ~(15 << shift)) | (actual << shift));
                    }
                }
            }
            boolean nonzero = masked == SKY || masked != DARK && !allZero(masked);
            present.set(section, nonzero); empty.set(section, !nonzero);
            if (nonzero) result.add(masked);
        }
        updates.clear(); updates.addAll(result);
    }

    private static boolean allZero(byte[] data) { for (byte value : data) if (value != 0) return false; return true; }
    private static BitSet union(BitSet a, BitSet b) { BitSet out = (BitSet) a.clone(); out.or(b); return out; }
    @SuppressWarnings("unchecked")
    private static Packet<? super ClientGamePacketListener> gamePacket(Packet<?> packet) { return (Packet<? super ClientGamePacketListener>) packet; }
    private static final class ChunkView {
        final BitSet blocks = new BitSet();
        final BitSet lights = new BitSet();
        long lightEpoch = -1;
    }
    private static final class SectionWork {
        final SectionPos section;
        int cursor;
        long epoch = -1;
        boolean hidden;
        boolean rerun;
        DataLayer sky, block;
        SectionWork(SectionPos section) { this.section = section; }
    }
    private record EntitySight(AABB box, long epoch, long until, boolean visible) {}
}

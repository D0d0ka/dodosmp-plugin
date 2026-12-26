package dodo.dodosmpplugin.antixray;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodosmpPlugin;
import dodo.dodosmpplugin.feature.AntiXrayFeature;
import dodo.dodosmpplugin.mixin.AntiXrayBlockEntityInfoAccessor;
import dodo.dodosmpplugin.mixin.AntiXrayChunkDataAccessor;
import it.unimi.dsi.fastutil.longs.*;
import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** Camera-connected 16x16x16 sections, published atomically in ordinary chunk packets. */
public final class ClientWorldView {
    private static final int ROOT = 64;
    private static final Direction[] DIRECTIONS = Direction.values();
    private final ServerPlayer player;
    private final ServerLevel level;
    private final PalettedContainerFactory factory;
    private final WaypointVisibility waypoints;
    private final Long2ObjectOpenHashMap<ChunkView> chunks = new Long2ObjectOpenHashMap<>();
    private final Long2ByteOpenHashMap pending = new Long2ByteOpenHashMap();
    private final LongArrayFIFOQueue priority = new LongArrayFIFOQueue();
    private final LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
    private final LongLinkedOpenHashSet dirty = new LongLinkedOpenHashSet();
    private final LongLinkedOpenHashSet surfaceChecks = new LongLinkedOpenHashSet();
    private BlockPos lastCamera;
    private String material;
    private BlockState cover;
    private PalettedContainer<BlockState> coverPalette;
    private boolean sending;
    private boolean wasEnabled = AntiXrayFeature.enabled();

    public ClientWorldView(ServerPlayer player) {
        this.player = player; level = player.level();
        factory = PalettedContainerFactory.create(level.registryAccess());
        waypoints = new WaypointVisibility(player);
        updateMaterial();
    }
    public ServerLevel level() { return level; }
    public boolean hasPendingWork() { return !pending.isEmpty() || !dirty.isEmpty() || !surfaceChecks.isEmpty(); }
    public BlockState coverBlock() { return cover; }

    private void updateMaterial() {
        String dimension = level.dimension().identifier().toString();
        String configured = DodoConfig.getInstance().getAntiXrayBlock(dimension);
        if (configured.equals(material)) return;
        material = configured;
        Identifier id = Identifier.tryParse(configured);
        BlockState selected = id == null ? null : BuiltInRegistries.BLOCK.getOptional(id).map(block -> block.defaultBlockState()).orElse(null);
        if (selected == null || !selected.isSolidRender() || selected.hasBlockEntity()) {
            String fallback = DodoConfig.defaultAntiXrayBlocks().getOrDefault(dimension, "minecraft:stone");
            selected = BuiltInRegistries.BLOCK.getValue(Identifier.parse(fallback)).defaultBlockState();
            DodosmpPlugin.LOGGER.warn("[DodoSMP] Invalid anti-xray block '{}' for {}; using {}", configured, dimension, fallback);
        }
        cover = selected;
        coverPalette = new PalettedContainer<>(cover, factory.blockStatesStrategy());
        dirty.addAll(chunks.keySet());
    }

    public void worldChanged(BlockPos pos, BlockState before, BlockState after) {
        ChunkView chunk = chunks.get(chunkKey(pos));
        if (!AntiXrayFeature.enabled() || chunk == null || chunk.mask == null) return;
        if (pos.getY() >= chunk.mask.ceiling(pos.getX(), pos.getZ()) && (SurfaceProfiles.terrain(before) || SurfaceProfiles.terrain(after))) surfaceChecks.add(chunkKey(pos));
        int index = level.getSectionIndex(pos.getY());
        if (index < 0 || index >= chunk.incoming.length) return;
        if (traversable(before) != traversable(after)) {
            chunk.exits[index] = 0;
            int reached = chunk.incoming[index] & 127;
            if (reached != 0) enqueue(SectionPos.asLong(pos), reached, true);
            BlockPos camera = BlockPos.containing(player.getCamera().getEyePosition());
            if (SectionPos.of(camera).asLong() == SectionPos.asLong(pos)) seedCamera(camera);
        }
    }

    public boolean canSeeEntity(Entity entity) {
        BlockPos feet = entity.blockPosition();
        return level.isOutsideBuildHeight(feet) || shown(feet) || shown(BlockPos.containing(entity.getEyePosition()));
    }

    public Packet<?> filter(Packet<?> packet) {
        if (sending) return packet;
        if (packet instanceof ClientboundForgetLevelChunkPacket forget) {
            long key = forget.pos().toLong();
            chunks.remove(key); dirty.remove(key); surfaceChecks.remove(key);
            for (int s = 0; s < level.getSectionsCount(); s++) pending.remove(SectionPos.asLong(forget.pos().x, level.getSectionYFromSectionIndex(s), forget.pos().z));
            return packet;
        }
        if (packet instanceof ClientboundLevelChunkWithLightPacket chunk) {
            LevelChunk real = level.getChunkSource().getChunkNow(chunk.getX(), chunk.getZ());
            if (real == null) return AntiXrayFeature.enabled() ? null : packet;
            if (!AntiXrayFeature.enabled()) {
                chunks.put(real.getPos().toLong(), new ChunkView(real, null));
                return packet;
            }
            return maskChunk(chunk, real);
        }
        if (packet instanceof ClientboundBundlePacket bundle) {
            List<Packet<? super ClientGamePacketListener>> kept = new ArrayList<>();
            boolean changed = false;
            for (var child : bundle.subPackets()) {
                Packet<?> filtered = filter(child); changed |= filtered != child;
                if (filtered != null) kept.add(gamePacket(filtered));
            }
            return !changed ? packet : kept.isEmpty() ? null : new ClientboundBundlePacket(kept);
        }
        if (packet instanceof ClientboundTrackedWaypointPacket waypoint) return waypoints.filter(waypoint);
        if (!AntiXrayFeature.enabled()) return packet;
        if (packet instanceof ClientboundBlockUpdatePacket update) {
            if (!chunks.containsKey(chunkKey(update.getPos()))) return null;
            return shown(update.getPos()) ? packet : new ClientboundBlockUpdatePacket(update.getPos(), cover);
        }
        if (packet instanceof ClientboundSectionBlocksUpdatePacket update) {
            boolean[] masked = {false}, received = {true};
            update.runUpdates((pos, state) -> { received[0] &= chunks.containsKey(chunkKey(pos)); masked[0] |= !shown(pos); });
            if (!received[0]) return null;
            if (!masked[0]) return packet;
            SectionPos[] section = new SectionPos[1];
            var positions = new ShortOpenHashSet();
            var states = new LevelChunkSection(factory);
            update.runUpdates((pos, actual) -> {
                if (section[0] == null) section[0] = SectionPos.of(pos);
                positions.add(SectionPos.sectionRelativePos(pos));
                states.setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, shown(pos) ? actual : cover, false);
            });
            return positions.isEmpty() ? null : new ClientboundSectionBlocksUpdatePacket(section[0], positions, states);
        }
        if (packet instanceof ClientboundBlockEntityDataPacket update) return shown(update.getPos()) ? packet : null;
        if (packet instanceof ClientboundBlockEventPacket event) return shown(event.getPos()) ? packet : null;
        if (packet instanceof ClientboundBlockDestructionPacket destruction) return shown(destruction.getPos()) ? packet : null;
        if (packet instanceof ClientboundLevelEventPacket event && event.getType() == 2001) return shown(event.getPos()) ? packet : null;
        if (packet instanceof ClientboundLevelParticlesPacket particles) return shown(BlockPos.containing(particles.getX(), particles.getY(), particles.getZ())) ? packet : null;
        if (packet instanceof ClientboundLightUpdatePacket light) {
            ChunkView known = chunks.get(ChunkPos.asLong(light.getX(), light.getZ()));
            if (known == null) return null;
            var copy = new ClientboundLightUpdatePacket(known.real.getPos(), level.getLightEngine(), new BitSet(), new BitSet());
            copyLight(light.getLightData(), copy.getLightData()); maskLight(copy.getLightData(), known);
            return copy;
        }
        return packet;
    }

    private Packet<?> maskChunk(ClientboundLevelChunkWithLightPacket original, LevelChunk real) {
        ChunkView known = chunks.get(real.getPos().toLong());
        boolean fresh = known == null || known.mask == null || known.real != real;
        if (fresh) { known = new ChunkView(real, SurfaceProfiles.create(level, real)); chunks.put(real.getPos().toLong(), known); }
        BlockPos camera = BlockPos.containing(player.getCamera().getEyePosition());
        if ((camera.getX() >> 4) == real.getPos().x && (camera.getZ() >> 4) == real.getPos().z && !level.isOutsideBuildHeight(camera)
                && traversable(real.getBlockState(camera))) {
            known.revealed.set(level.getSectionIndex(camera.getY()));
            seedCamera(camera); // No masked cube around a spawning/flying player.
        }
        known.published.or(known.revealed);
        var fake = new LevelChunk(level, real.getPos());
        for (int section = 0; section < real.getSections().length; section++) {
            LevelChunkSection source = real.getSection(section);
            int kind = known.mask.section(section);
            if (kind == SurfaceProfiles.NONE || known.published.get(section) || !source.getStates().maybeHas(state -> state != cover)) {
                fake.getSections()[section] = source; continue;
            }
            if (kind == SurfaceProfiles.FULL) { fake.getSections()[section] = new LevelChunkSection(coverPalette, source.getBiomes()); continue; }
            var target = new LevelChunkSection(coverPalette.copy(), source.getBiomes());
            int y0 = level.getSectionYFromSectionIndex(section) << 4;
            for (int cell = 0; cell < 4096; cell++) {
                int x = cell & 15, y = cell >> 8, z = (cell >> 4) & 15;
                if (!known.mask.contains(x, y0 + y, z)) {
                    BlockState actual = source.getBlockState(x, y, z);
                    if (actual != cover) target.setBlockState(x, y, z, actual, false);
                }
            }
            fake.getSections()[section] = target;
        }
        var packet = new ClientboundLevelChunkWithLightPacket(fake, level.getLightEngine(), new BitSet(), new BitSet());
        packet.getChunkData().getHeightmaps().putAll(original.getChunkData().getHeightmaps());
        var tags = ((AntiXrayChunkDataAccessor) packet.getChunkData()).dodo$getBlockEntities();
        for (Object tag : ((AntiXrayChunkDataAccessor) original.getChunkData()).dodo$getBlockEntities()) {
            var info = (AntiXrayBlockEntityInfoAccessor) tag;
            int x = real.getPos().getMinBlockX() + ((info.dodo$getPackedXZ() >> 4) & 15);
            int z = real.getPos().getMinBlockZ() + (info.dodo$getPackedXZ() & 15);
            if (shown(x, info.dodo$getY(), z)) tags.add(tag);
        }
        copyLight(original.getLightData(), packet.getLightData()); maskLight(packet.getLightData(), known);
        if (fresh) wakeBorders(real.getPos());
        return packet;
    }

    private void wakeBorders(ChunkPos added) {
        for (Direction face : new Direction[]{Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST}) {
            ChunkView neighbor = chunks.get(ChunkPos.asLong(added.x + face.getStepX(), added.z + face.getStepZ()));
            if (neighbor == null) continue;
            for (int index = 0; index < neighbor.incoming.length; index++) if (neighbor.incoming[index] != 0) {
                neighbor.exits[index] &= (byte) ~(1 << face.getOpposite().ordinal());
                enqueue(SectionPos.asLong(neighbor.real.getPos().x, level.getSectionYFromSectionIndex(index), neighbor.real.getPos().z), neighbor.incoming[index] & 127, false);
            }
        }
    }

    public void prepareTick() {
        if (level != player.level()) return;
        updateMaterial();
        boolean enabled = AntiXrayFeature.enabled();
        if (enabled != wasEnabled) {
            wasEnabled = enabled; pending.clear(); queue.clear(); priority.clear(); surfaceChecks.clear(); lastCamera = null;
            dirty.addAll(chunks.keySet());
            if (enabled) for (ChunkView chunk : chunks.values()) {
                chunk.revealed.clear(); chunk.published.clear(); Arrays.fill(chunk.incoming, (byte) 0); Arrays.fill(chunk.exits, (byte) 0);
            }
        }
        if (enabled && !surfaceChecks.isEmpty()) {
            long key = surfaceChecks.removeFirstLong(); ChunkView chunk = chunks.get(key);
            if (chunk != null && chunk.mask != null) {
                SurfaceProfiles.Mask fresh = SurfaceProfiles.create(level, chunk.real);
                if (!chunk.mask.sameAs(fresh)) { chunk.mask = fresh; dirty.add(key); }
            }
        }
        if (enabled) {
            BlockPos camera = BlockPos.containing(player.getCamera().getEyePosition());
            if (lastCamera == null || !SectionPos.of(camera).equals(SectionPos.of(lastCamera)) || camera.distSqr(lastCamera) >= 16) seedCamera(camera);
        }
        waypoints.refresh(this::send);
    }

    private void seedCamera(BlockPos camera) {
        if (level.isOutsideBuildHeight(camera)) return;
        ChunkView chunk = chunks.get(chunkKey(camera));
        if (chunk == null || chunk.mask == null || !traversable(chunk.real.getBlockState(camera))) return;
        int index = level.getSectionIndex(camera.getY());
        chunk.seeds[index] = ((camera.getY() & 15) << 8) | ((camera.getZ() & 15) << 4) | (camera.getX() & 15);
        lastCamera = camera;
        enqueue(SectionPos.asLong(camera), ROOT, true);
    }

    private void enqueue(long section, int faces, boolean urgent) {
        if (level.isOutsideBuildHeight(SectionPos.y(section) << 4) || !chunks.containsKey(SectionPos.sectionToChunk(section))) return;
        byte previous = pending.get(section);
        pending.put(section, (byte) ((previous & 127) | faces));
        if (urgent) priority.enqueue(section);
        else if (previous == 0) queue.enqueue(section);
    }

    public void refresh(long deadline) {
        if (level != player.level()) return;
        DiscoveryBudget budget = AntiXrayFeature.discoveryBudget();
        if (AntiXrayFeature.enabled() && !pending.isEmpty() && budget.start(deadline)) {
            try {
                int skipped = 0;
                while ((!priority.isEmpty() || !queue.isEmpty()) && skipped < 256) {
                    long key = !priority.isEmpty() ? priority.firstLong() : queue.firstLong();
                    int inputs = pending.get(key) & 127;
                    if (inputs != 0 && !budget.node()) break;
                    if (!priority.isEmpty()) priority.dequeueLong(); else queue.dequeueLong();
                    pending.remove(key);
                    if (inputs == 0) { skipped++; continue; }
                    discover(SectionPos.of(key), inputs);
                }
            } finally { budget.finish(); }
        }
        // Bulk chunk palettes apply each newly revealed section atomically on
        // vanilla clients, without thousands of individual block-update calls.
        int sent = 0;
        while (!dirty.isEmpty() && sent < 4 && budget.publish()) {
            long key = dirty.removeFirstLong(); ChunkView chunk = chunks.get(key);
            if (chunk != null) player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk.real, level.getLightEngine(), null, null));
            sent++;
        }
    }

    private void discover(SectionPos pos, int inputs) {
        ChunkView chunk = chunks.get(pos.chunk().toLong());
        if (chunk == null || chunk.mask == null) return;
        int index = level.getSectionIndex(pos.minBlockY());
        LevelChunkSection source = chunk.real.getSection(index);
        chunk.incoming[index] |= (byte) inputs;
        if (!chunk.revealed.get(index)) {
            chunk.revealed.set(index);
            if (chunk.mask.section(index) == SurfaceProfiles.NONE || cover.getLightEmission() == 0 && !source.getStates().maybeHas(state -> state != cover)) chunk.published.set(index);
            else dirty.add(chunk.real.getPos().toLong());
        }
        SectionVisibility visibility = SectionVisibility.get(level, pos, source);
        int outgoing = (inputs & ROOT) != 0 ? visibility.fromCamera(source, chunk.seeds[index]) : 0;
        for (int face = 0; face < 6; face++) if ((inputs & (1 << face)) != 0) outgoing |= visibility.fromFace(face);
        if (outgoing == SectionVisibility.ALL_FACES) chunk.incoming[index] |= SectionVisibility.ALL_FACES;
        outgoing &= ~(chunk.exits[index] & 63);
        for (Direction face : DIRECTIONS) if ((outgoing & (1 << face.ordinal())) != 0) {
            SectionPos neighbor = pos.offset(face.getStepX(), face.getStepY(), face.getStepZ());
            if (level.isOutsideBuildHeight(neighbor.minBlockY())) { chunk.exits[index] |= (byte) (1 << face.ordinal()); continue; }
            if (!chunks.containsKey(neighbor.chunk().toLong())) continue;
            chunk.exits[index] |= (byte) (1 << face.ordinal());
            int entry = 1 << face.getOpposite().ordinal();
            ChunkView target = chunks.get(neighbor.chunk().toLong());
            if ((target.incoming[level.getSectionIndex(neighbor.minBlockY())] & entry) == 0) enqueue(neighbor.asLong(), entry, false);
        }
    }

    public boolean shown(BlockPos pos) { return shown(pos.getX(), pos.getY(), pos.getZ()); }
    private boolean shown(int x, int y, int z) {
        ChunkView chunk = chunks.get(ChunkPos.asLong(x >> 4, z >> 4));
        return chunk != null && chunk.mask != null && (level.isOutsideBuildHeight(y) || !chunk.mask.contains(x, y, z) || chunk.published.get(level.getSectionIndex(y)));
    }
    private static long chunkKey(BlockPos pos) { return ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4); }
    public static boolean traversable(BlockState state) {
        if (state.isSolidRender()) return false;
        if (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof TrapDoorBlock) return state.getValue(BlockStateProperties.OPEN);
        return true;
    }
    private void send(Packet<?> packet) { sending = true; try { player.connection.send(packet); } finally { sending = false; } }

    private void maskLight(ClientboundLightUpdatePacketData data, ChunkView chunk) {
        if (chunk.mask == null) return;
        maskLayer(data.getSkyYMask(), data.getEmptySkyYMask(), data.getSkyUpdates(), chunk, true);
        maskLayer(data.getBlockYMask(), data.getEmptyBlockYMask(), data.getBlockUpdates(), chunk, false);
    }
    private void maskLayer(BitSet present, BitSet empty, List<byte[]> arrays, ChunkView chunk, boolean sky) {
        BitSet included = (BitSet) present.clone(); included.or(empty); included.or(chunk.mask.lightSections);
        List<byte[]> output = new ArrayList<>(); int sourceIndex = 0;
        for (int s = included.nextSetBit(0); s >= 0; s = included.nextSetBit(s + 1)) {
            byte[] source = present.get(s) ? arrays.get(sourceIndex++) : null;
            if (s == 0 || s > level.getSectionsCount() || chunk.mask.section(s - 1) == SurfaceProfiles.NONE || chunk.published.get(s - 1)) {
                if (source != null) output.add(source);
                continue;
            }
            byte[] masked = null;
            int y0 = (level.getMinSectionY() + s - 1) << 4;
            if (chunk.mask.section(s - 1) == SurfaceProfiles.MIXED) {
                masked = source == null ? new byte[2048] : source.clone();
                for (int cell = 0; cell < 4096; cell++) {
                    int x = cell & 15, y = y0 + (cell >> 8), z = (cell >> 4) & 15;
                    if (chunk.mask.contains(x, y, z)) masked[cell >> 1] &= (byte) ~(15 << ((cell & 1) * 4));
                    else if (source == null && sky && !empty.get(s)) {
                        int value = level.getLightEngine().getLayerListener(LightLayer.SKY).getLightValue(new BlockPos(chunk.real.getPos().getMinBlockX() + x, y, chunk.real.getPos().getMinBlockZ() + z));
                        masked[cell >> 1] |= (byte) (value << ((cell & 1) * 4));
                    }
                }
            }
            boolean nonzero = masked != null && !allZero(masked);
            present.set(s, nonzero); empty.set(s, !nonzero);
            if (nonzero) output.add(masked);
        }
        arrays.clear(); arrays.addAll(output);
    }
    private static boolean allZero(byte[] data) { for (byte value : data) if (value != 0) return false; return true; }
    private static void copyLight(ClientboundLightUpdatePacketData source, ClientboundLightUpdatePacketData target) {
        target.getSkyYMask().clear(); target.getSkyYMask().or(source.getSkyYMask());
        target.getEmptySkyYMask().clear(); target.getEmptySkyYMask().or(source.getEmptySkyYMask());
        target.getBlockYMask().clear(); target.getBlockYMask().or(source.getBlockYMask());
        target.getEmptyBlockYMask().clear(); target.getEmptyBlockYMask().or(source.getEmptyBlockYMask());
        target.getSkyUpdates().clear(); target.getSkyUpdates().addAll(source.getSkyUpdates());
        target.getBlockUpdates().clear(); target.getBlockUpdates().addAll(source.getBlockUpdates());
    }
    @SuppressWarnings("unchecked")
    private static Packet<? super ClientGamePacketListener> gamePacket(Packet<?> packet) { return (Packet<? super ClientGamePacketListener>) packet; }
    private final class ChunkView {
        final LevelChunk real;
        SurfaceProfiles.Mask mask;
        final BitSet revealed = new BitSet(), published = new BitSet();
        final byte[] incoming = new byte[level.getSectionsCount()], exits = new byte[level.getSectionsCount()];
        final int[] seeds = new int[level.getSectionsCount()];
        ChunkView(LevelChunk real, SurfaceProfiles.Mask mask) { this.real = real; this.mask = mask; }
    }
}

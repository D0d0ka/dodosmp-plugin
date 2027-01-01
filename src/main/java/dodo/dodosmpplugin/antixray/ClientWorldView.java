package dodo.dodosmpplugin.antixray;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodosmpPlugin;
import dodo.dodosmpplugin.feature.AntiXrayFeature;
import dodo.dodosmpplugin.feature.FarlandsFeature;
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
import java.util.BitSet;
import java.util.List;

/** Exact connected spaces, computed per 16-cube and published in bulk vanilla chunk packets. */
public final class ClientWorldView {
    private static final Direction[] DIRECTIONS = Direction.values();
    private final ServerPlayer player;
    private final ServerLevel level;
    private final PalettedContainerFactory factory;
    private final WaypointVisibility waypoints;
    private final java.util.function.Consumer<Packet<?>> waypointSender = this::send;
    private final Long2ObjectOpenHashMap<ChunkView> chunks = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet pending = new LongOpenHashSet();
    private final LongOpenHashSet occluded = new LongOpenHashSet();
    private final int[] portalSamples = new int[10], portalScores = new int[10];
    private int sightRays;
    private final int[] skyColumns = new int[256];
    private final BlockPos.MutableBlockPos lightPosition = new BlockPos.MutableBlockPos();
    private boolean sightChanged;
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
        boolean geometry = SurfaceProfiles.terrain(before) || SurfaceProfiles.terrain(after) || traversable(before) != traversable(after);
        if (geometry && (pos.getY() >= chunk.mask.ceiling(pos.getX(), pos.getZ()) || chunk.mask.exterior(pos.getX(), pos.getY(), pos.getZ()))) {
            surfaceChecks.add(chunkKey(pos));
            int x = pos.getX() & 15, z = pos.getZ() & 15;
            if (x == 0) checkSurface(pos.getX() - 1, pos.getZ());
            if (x == 15) checkSurface(pos.getX() + 1, pos.getZ());
            if (z == 0) checkSurface(pos.getX(), pos.getZ() - 1);
            if (z == 15) checkSurface(pos.getX(), pos.getZ() + 1);
        }
        int index = level.getSectionIndex(pos.getY());
        if (index < 0 || index >= chunk.sections.length) return;
        chunk.rendered[index] = null;
        if (traversable(before) != traversable(after)) {
            sightChanged = true;
            if (chunk.sections[index] != null) enqueue(SectionPos.asLong(pos), true);
            BlockPos camera = BlockPos.containing(player.getCamera().getEyePosition());
            if (SectionPos.of(camera).asLong() == SectionPos.asLong(pos)) seedCamera(camera);
        }
    }

    public boolean canSeeEntity(Entity entity) {
        BlockPos feet = entity.blockPosition();
        return level.isOutsideBuildHeight(feet) || shown(feet) || shown(BlockPos.containing(entity.getEyePosition()));
    }

    private void checkSurface(int x, int z) {
        long key = ChunkPos.asLong(x >> 4, z >> 4);
        if (chunks.containsKey(key)) surfaceChecks.add(key);
    }

    public Packet<?> filter(Packet<?> packet) {
        if (sending) return packet;
        if (packet instanceof ClientboundForgetLevelChunkPacket forget) {
            long key = forget.pos().toLong();
            chunks.remove(key); dirty.remove(key); surfaceChecks.remove(key);
            for (int s = 0; s < level.getSectionsCount(); s++) {
                long section = SectionPos.asLong(forget.pos().x, level.getSectionYFromSectionIndex(s), forget.pos().z);
                pending.remove(section); occluded.remove(section);
            }
            return packet;
        }
        if (packet instanceof ClientboundLevelChunkWithLightPacket chunk) {
            LevelChunk real = level.getChunkSource().getChunkNow(chunk.getX(), chunk.getZ());
            if (real == null) return AntiXrayFeature.enabled() ? null : packet;
            if (!AntiXrayFeature.enabled() || FarlandsFeature.transientChunk(real)) {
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
            if (FarlandsFeature.transientChunk(known.real)) return packet;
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
            seedCamera(camera);
            // Resolve just this cube synchronously so spawning never wraps the
            // camera in fake stone. Other rooms in the cube still stay hidden.
            discover(SectionPos.of(camera));
            pending.remove(SectionPos.asLong(camera));
        }
        for (SectionState section : known.sections) if (section != null) section.publish();
        dirty.remove(real.getPos().toLong());
        var sections = new LevelChunkSection[real.getSections().length];
        for (int section = 0; section < real.getSections().length; section++) {
            LevelChunkSection source = real.getSection(section);
            int kind = known.mask.section(section);
            SectionState visibility = known.sections[section];
            if (kind == SurfaceProfiles.NONE || visibility != null && visibility.publishedFull || !source.getStates().maybeHas(state -> state != cover)) {
                sections[section] = source; continue;
            }
            long revision = ((SectionRevision) source).dodo$revision();
            int published = visibility == null ? 0 : visibility.publishedVersion;
            Rendered cached = known.rendered[section];
            if (cached != null && cached.source == source && cached.revision == revision && cached.mask == known.mask
                    && cached.material == cover && cached.published == published && cached.section.getBiomes() == source.getBiomes()) {
                sections[section] = cached.section;
                continue;
            }
            LevelChunkSection target;
            if (kind == SurfaceProfiles.FULL && (visibility == null || visibility.published.isEmpty())) {
                target = new LevelChunkSection(coverPalette, source.getBiomes());
            } else {
                PalettedContainer<BlockState> states = coverPalette.copy();
                BitSet cells = visibleCells(known, section);
                // This palette is private until construction; count blocks once
                // afterwards instead of updating section counters for every cell.
                states.acquire();
                try {
                    for (int cell = cells.nextSetBit(0); cell >= 0; cell = cells.nextSetBit(cell + 1)) {
                        int x = cell & 15, y = cell >> 8, z = (cell >> 4) & 15;
                        BlockState actual = source.getBlockState(x, y, z);
                        if (actual != cover) states.getAndSetUnchecked(x, y, z, actual);
                    }
                } finally {
                    states.release();
                }
                target = new LevelChunkSection(states, source.getBiomes());
            }
            sections[section] = target;
            known.rendered[section] = new Rendered(source, revision, known.mask, cover, published, target);
        }
        // Supply all sections up front: do not allocate a disposable set of air
        // sections/biome palettes only to replace every one of them immediately.
        var fake = new LevelChunk(level, real.getPos(), UpgradeData.EMPTY, new net.minecraft.world.ticks.LevelChunkTicks<>(),
                new net.minecraft.world.ticks.LevelChunkTicks<>(), 0L, sections, null, null);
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
            surfaceChecks.add(neighbor.real.getPos().toLong());
            for (int index = 0; index < neighbor.sections.length; index++) {
                SectionState state = neighbor.sections[index];
                if (state != null && (state.openFaces & (1 << face.getOpposite().ordinal())) != 0) {
                    enqueue(SectionPos.asLong(added.x, level.getSectionYFromSectionIndex(index), added.z), false);
                }
            }
        }
    }

    public void prepareTick() {
        if (level != player.level()) return;
        updateMaterial();
        boolean enabled = AntiXrayFeature.enabled();
        if (enabled != wasEnabled) {
            wasEnabled = enabled; pending.clear(); occluded.clear(); queue.clear(); priority.clear(); surfaceChecks.clear(); lastCamera = null;
            dirty.addAll(chunks.keySet());
            if (enabled) for (ChunkView chunk : chunks.values()) {
                java.util.Arrays.fill(chunk.sections, null); java.util.Arrays.fill(chunk.rendered, null);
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
            if (lastCamera == null || (camera.getX() >> 4) != (lastCamera.getX() >> 4) || (camera.getY() >> 4) != (lastCamera.getY() >> 4) || (camera.getZ() >> 4) != (lastCamera.getZ() >> 4) || camera.distSqr(lastCamera) >= 1) {
                retryOccluded();
                seedCamera(camera);
            }
            if (sightChanged) { sightChanged = false; retryOccluded(); }
        }
        waypoints.refresh(waypointSender);
    }

    private void retryOccluded() {
        for (long section : occluded) enqueue(section, false);
        occluded.clear();
    }

    private void seedCamera(BlockPos camera) {
        if (level.isOutsideBuildHeight(camera)) return;
        ChunkView chunk = chunks.get(chunkKey(camera));
        if (chunk == null || chunk.mask == null || !traversable(chunk.real.getBlockState(camera))) return;
        lastCamera = camera;
        enqueue(SectionPos.asLong(camera), true);
    }

    private void enqueue(long section, boolean urgent) {
        if (level.isOutsideBuildHeight(SectionPos.y(section) << 4)) return;
        ChunkView chunk = chunks.get(SectionPos.sectionToChunk(section));
        if (chunk == null || chunk.mask == null) return;
        boolean added = pending.add(section);
        if (urgent) priority.enqueue(section);
        else if (added) queue.enqueue(section);
    }

    public void refresh(long deadline) {
        if (level != player.level()) return;
        DiscoveryBudget budget = AntiXrayFeature.discoveryBudget();
        if (AntiXrayFeature.enabled() && !pending.isEmpty() && budget.start(deadline)) {
            try {
                int skipped = 0;
                while ((!priority.isEmpty() || !queue.isEmpty()) && skipped < 256) {
                    long key = !priority.isEmpty() ? priority.firstLong() : queue.firstLong();
                    boolean needed = pending.contains(key);
                    if (needed && !budget.node()) break;
                    if (!priority.isEmpty()) priority.dequeueLong(); else queue.dequeueLong();
                    pending.remove(key);
                    if (!needed) { skipped++; continue; }
                    discover(SectionPos.of(key));
                }
            } finally { budget.finish(); }
        }
        // Bulk chunk palettes apply each newly revealed section atomically on
        // vanilla clients, without thousands of individual block-update calls.
        int sent = 0;
        while (!dirty.isEmpty() && sent < 4 && System.nanoTime() < deadline && budget.publish()) {
            long key = dirty.removeFirstLong(); ChunkView chunk = chunks.get(key);
            if (chunk != null) player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk.real, level.getLightEngine(), null, null));
            sent++;
        }
    }

    private void discover(SectionPos pos) {
        sightRays = 0;
        ChunkView chunk = chunks.get(pos.chunk().toLong());
        if (chunk == null || chunk.mask == null) return;
        int index = level.getSectionIndex(pos.minBlockY());
        SectionState state = chunk.sections[index];
        if (state == null) chunk.sections[index] = state = new SectionState();
        int previousVisible = state.visibleCount, previousOpen = state.open.cardinality();
        int oldFaces = state.openFaces;
        LevelChunkSection source = chunk.real.getSection(index);
        SectionVisibility analysis = SectionVisibility.get(level, pos, source);
        if (state.analysis != analysis) {
            state.analysis = analysis; state.components.clear(); state.open.clear(); state.openFaces = 0;
            // Retain already explored spaces after a block edit/cache eviction.
            // A newly broken visible wall can now connect to the room behind it.
            BitSet remembered = (BitSet) state.visible.clone();
            for (int cell = remembered.nextSetBit(0); cell >= 0; cell = remembered.nextSetBit(cell + 1)) activate(state, analysis.component(cell));
        }
        BlockPos camera = BlockPos.containing(player.getCamera().getEyePosition());
        if (SectionPos.of(camera).equals(pos)) activate(state, analysis.component(localCell(camera)));
        boolean blocked = false;
        incoming: for (Direction face : DIRECTIONS) {
            if (analysis.allOpen() && !state.open.isEmpty()) break;
            SectionPos adjacent = pos.offset(face.getStepX(), face.getStepY(), face.getStepZ());
            if (level.isOutsideBuildHeight(adjacent.minBlockY())) continue;
            ChunkView neighbor = chunks.get(adjacent.chunk().toLong());
            if (neighbor == null) continue;
            SectionState reached = neighbor.sections[level.getSectionIndex(adjacent.minBlockY())];
            if (reached == null || (reached.openFaces & (1 << face.getOpposite().ordinal())) == 0) continue;
            BitSet tried = new BitSet();
            for (int slot = 0; slot < 256; slot++) {
                if (!reached.open.get(SectionVisibility.faceCell(face.getOpposite(), slot))) continue;
                int cell = SectionVisibility.faceCell(face, slot), component = analysis.component(cell);
                if (component == 0) { state.visible.set(cell); continue; } // Exposed wall skin.
                if (state.components.get(component) || tried.get(component)) continue;
                tried.set(component);
                if (!portalVisible(pos, face, component, analysis, reached)) { blocked = true; continue; }
                activate(state, component);
                if (analysis.allOpen()) break incoming;
            }
        }
        if (blocked) occluded.add(pos.asLong()); else occluded.remove(pos.asLong());
        state.visibleCount = state.visible.cardinality();
        if (state.visibleCount != previousVisible) {
            if (chunk.mask.section(index) == SurfaceProfiles.NONE || cover.getLightEmission() == 0 && !source.getStates().maybeHas(block -> block != cover)) state.publish();
            else dirty.add(chunk.real.getPos().toLong());
        }
        if (state.open.cardinality() != previousOpen || oldFaces != state.openFaces) {
            for (Direction face : DIRECTIONS) if (((oldFaces | state.openFaces) & (1 << face.ordinal())) != 0) {
                SectionPos adjacent = pos.offset(face.getStepX(), face.getStepY(), face.getStepZ());
                enqueue(adjacent.asLong(), false);
            }
        }
    }

    /** At most ten rays per candidate component/face, never a ray per cave block. */
    private boolean portalVisible(SectionPos pos, Direction face, int component, SectionVisibility analysis, SectionState reached) {
        if (sightRays >= 16) return false;
        java.util.Arrays.fill(portalScores, Integer.MAX_VALUE);
        java.util.Arrays.fill(portalSamples, -1);
        var eye = player.getCamera().getEyePosition();
        int cameraU = face.getAxis() == Direction.Axis.X ? (int) Math.floor(eye.z) - pos.minBlockZ() : (int) Math.floor(eye.x) - pos.minBlockX();
        int cameraV = face.getAxis() == Direction.Axis.Y ? (int) Math.floor(eye.z) - pos.minBlockZ() : (int) Math.floor(eye.y) - pos.minBlockY();
        cameraU = Math.clamp(cameraU, 0, 15); cameraV = Math.clamp(cameraV, 0, 15);
        for (int slot = 0; slot < 256; slot++) {
            int cell = SectionVisibility.faceCell(face, slot);
            if (analysis.component(cell) != component || !reached.open.get(SectionVisibility.faceCell(face.getOpposite(), slot))) continue;
            int u = slot & 15, v = slot >> 4;
            for (int sample = 0; sample < 10; sample++) {
                int targetU = sample == 0 ? cameraU : grid((sample - 1) % 3);
                int targetV = sample == 0 ? cameraV : grid((sample - 1) / 3);
                int score = (u - targetU) * (u - targetU) + (v - targetV) * (v - targetV);
                if (score < portalScores[sample]) { portalScores[sample] = score; portalSamples[sample] = cell; }
            }
        }
        for (int sample = 0; sample < 10; sample++) {
            int cell = portalSamples[sample];
            if (cell < 0) continue;
            boolean duplicate = false;
            for (int previous = 0; previous < sample; previous++) duplicate |= portalSamples[previous] == cell;
            if (duplicate) continue;
            if (sightRays++ >= 16) return false;
            if (clearSight(pos.minBlockX() + (cell & 15) + .5,
                    pos.minBlockY() + (cell >> 8) + .5, pos.minBlockZ() + ((cell >> 4) & 15) + .5)) return true;
        }
        return false;
    }

    private static int grid(int index) { return index == 0 ? 7 : index == 1 ? 0 : 15; }

    /** Read only already-received chunks; conservative voxel DDA with a fixed maximum cost. */
    private boolean clearSight(double targetX, double targetY, double targetZ) {
        var eye = player.getCamera().getEyePosition();
        double dx = targetX - eye.x, dy = targetY - eye.y, dz = targetZ - eye.z;
        int x = (int) Math.floor(eye.x), y = (int) Math.floor(eye.y), z = (int) Math.floor(eye.z);
        int endX = (int) Math.floor(targetX), endY = (int) Math.floor(targetY), endZ = (int) Math.floor(targetZ);
        int stepX = Double.compare(dx, 0), stepY = Double.compare(dy, 0), stepZ = Double.compare(dz, 0);
        double deltaX = stepX == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dx);
        double deltaY = stepY == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dy);
        double deltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dz);
        double nextX = stepX == 0 ? Double.POSITIVE_INFINITY : (stepX > 0 ? x + 1 - eye.x : eye.x - x) * deltaX;
        double nextY = stepY == 0 ? Double.POSITIVE_INFINITY : (stepY > 0 ? y + 1 - eye.y : eye.y - y) * deltaY;
        double nextZ = stepZ == 0 ? Double.POSITIVE_INFINITY : (stepZ > 0 ? z + 1 - eye.z : eye.z - z) * deltaZ;
        ChunkView chunk = null; int chunkX = Integer.MIN_VALUE, chunkZ = Integer.MIN_VALUE;
        for (int steps = 0; steps < 1_024; steps++) {
            if (level.isOutsideBuildHeight(y)) return false;
            if ((x >> 4) != chunkX || (z >> 4) != chunkZ) {
                chunkX = x >> 4; chunkZ = z >> 4;
                chunk = chunks.get(ChunkPos.asLong(chunkX, chunkZ));
                if (chunk == null) return false;
            }
            LevelChunkSection section = chunk.real.getSection(level.getSectionIndex(y));
            if (!section.hasOnlyAir() && !traversable(section.getBlockState(x & 15, y & 15, z & 15))) return false;
            if (x == endX && y == endY && z == endZ) return true;
            if (nextX <= nextY && nextX <= nextZ) { x += stepX; nextX += deltaX; }
            else if (nextY <= nextZ) { y += stepY; nextY += deltaY; }
            else { z += stepZ; nextZ += deltaZ; }
        }
        return false;
    }

    private static void activate(SectionState state, int component) {
        if (component == 0 || state.components.get(component)) return;
        state.components.set(component);
        state.analysis.reveal(component, state.open, state.visible);
        state.openFaces |= state.analysis.faces(component);
    }

    private static int localCell(BlockPos pos) { return ((pos.getY() & 15) << 8) | ((pos.getZ() & 15) << 4) | (pos.getX() & 15); }

    public boolean shown(BlockPos pos) { return shown(pos.getX(), pos.getY(), pos.getZ()); }
    private boolean shown(int x, int y, int z) {
        ChunkView chunk = chunks.get(ChunkPos.asLong(x >> 4, z >> 4));
        if (chunk == null) return false;
        if (FarlandsFeature.transientChunk(chunk.real)) return true;
        if (chunk.mask == null) return false;
        if (level.isOutsideBuildHeight(y) || !chunk.mask.contains(x, y, z)) return true;
        SectionState section = chunk.sections[level.getSectionIndex(y)];
        return section != null && section.published.get(((y & 15) << 8) | ((z & 15) << 4) | (x & 15));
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
            SectionState visibility = s > 0 && s <= level.getSectionsCount() ? chunk.sections[s - 1] : null;
            if (s == 0 || s > level.getSectionsCount() || chunk.mask.section(s - 1) == SurfaceProfiles.NONE || visibility != null && visibility.publishedFull) {
                if (source != null) output.add(source);
                continue;
            }
            if (source == null && empty.get(s)) continue;
            BitSet cells = visibleCells(chunk, s - 1);
            byte[] masked = null;
            boolean nonzero = false;
            int y0 = (level.getMinSectionY() + s - 1) << 4;
            if (!cells.isEmpty() && (source != null || sky)) {
                masked = new byte[2048];
                if (source != null) {
                    // Copy visible runs directly; most cliff/ceiling runs contain
                    // many adjacent cells. Preserve half-byte edges exactly.
                    for (int begin = cells.nextSetBit(0); begin >= 0;) {
                        int end = cells.nextClearBit(begin), first = begin;
                        if ((first & 1) != 0) { masked[first >> 1] |= (byte) (source[first >> 1] & 240); first++; }
                        int bytes = (end >> 1) - (first >> 1);
                        if (bytes > 0) System.arraycopy(source, first >> 1, masked, first >> 1, bytes);
                        if ((end & 1) != 0) masked[end >> 1] |= (byte) (source[end >> 1] & 15);
                        begin = cells.nextSetBit(end);
                    }
                    nonzero = !allZero(masked);
                } else {
                    var listener = level.getLightEngine().getLayerListener(LightLayer.SKY);
                    boolean implicitSky = listener.getDataLayerData(SectionPos.of(chunk.real.getPos(), level.getSectionYFromSectionIndex(s - 1))) == null;
                    if (implicitSky) java.util.Arrays.fill(skyColumns, -1);
                    for (int cell = cells.nextSetBit(0); cell >= 0; cell = cells.nextSetBit(cell + 1)) {
                        int shift = (cell & 1) * 4;
                        int value;
                        if (implicitSky && skyColumns[cell & 255] >= 0) value = skyColumns[cell & 255];
                        else {
                            value = listener.getLightValue(lightPosition.set(chunk.real.getPos().getMinBlockX() + (cell & 15),
                                    y0 + (cell >> 8), chunk.real.getPos().getMinBlockZ() + ((cell >> 4) & 15)));
                            if (implicitSky) skyColumns[cell & 255] = value;
                        }
                        if (value != 0) { masked[cell >> 1] |= (byte) (value << shift); nonzero = true; }
                    }
                }
            }
            present.set(s, nonzero); empty.set(s, !nonzero);
            if (nonzero) output.add(masked);
        }
        arrays.clear(); arrays.addAll(output);
    }
    private static boolean allZero(byte[] values) { for (byte value : values) if (value != 0) return false; return true; }

    private static BitSet visibleCells(ChunkView chunk, int section) {
        BitSet outside = chunk.mask.visibleCells(section);
        SectionState state = chunk.sections[section];
        if (state == null || state.published.isEmpty()) return outside;
        if (state.combinedMask != chunk.mask || state.combinedVersion != state.publishedVersion) {
            state.combinedMask = chunk.mask; state.combinedVersion = state.publishedVersion;
            state.combined = (BitSet) outside.clone(); state.combined.or(state.published);
        }
        return state.combined;
    }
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
        final SectionState[] sections = new SectionState[level.getSectionsCount()];
        final Rendered[] rendered = new Rendered[level.getSectionsCount()];
        ChunkView(LevelChunk real, SurfaceProfiles.Mask mask) { this.real = real; this.mask = mask; }
    }
    private record Rendered(LevelChunkSection source, long revision, SurfaceProfiles.Mask mask, BlockState material,
                            int published, LevelChunkSection section) {}

    private static final class SectionState {
        SectionVisibility analysis;
        final BitSet components = new BitSet(), open = new BitSet(), visible = new BitSet(), published = new BitSet();
        int openFaces, publishedVersion, visibleCount, publishedCount;
        boolean publishedFull;
        SurfaceProfiles.Mask combinedMask;
        int combinedVersion;
        BitSet combined;
        void publish() {
            if (publishedCount == visibleCount) return;
            published.or(visible); publishedCount = visibleCount; publishedVersion++;
            publishedFull = publishedCount == 4096;
        }
    }

}

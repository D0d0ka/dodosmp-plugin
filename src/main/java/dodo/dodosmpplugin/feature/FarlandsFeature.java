package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.DodosmpPlugin;
import dodo.dodosmpplugin.farlands.TransientChunk;
import dodo.dodosmpplugin.farlands.FarlandsPlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.*;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.*;
import java.util.*;

/** Disposable terrain; only the player block ledger is persisted, never terrain. */
public final class FarlandsFeature implements DodoFeature {
    public static final String ID = "farlands";
    private static final Map<ServerLevel, Ledger> LEDGERS = new IdentityHashMap<>();
    private static boolean lastEnabled;
    private static final int PLACEMENTS_PER_TICK = 128;
    private record Block(BlockState state, CompoundTag entity) {}
    private static final class Ledger {
        final Map<LevelChunk, Set<BlockPos>> placed = new IdentityHashMap<>();
        final Map<Long, ArrayDeque<Block>> pending = new LinkedHashMap<>();
        final Map<Long, Integer> cursors = new HashMap<>();
    }

    @Override public String getId() { return ID; }
    public static boolean enabled() { return DodoConfig.getInstance().isEnabled(ID); }
    public static boolean transientChunk(ChunkAccess chunk) {
        if (chunk instanceof ImposterProtoChunk imposter) chunk = imposter.getWrapped();
        return ((TransientChunk) chunk).dodo$isFarlands();
    }

    /** Keep every chunk containing ordinary-world blocks completely untouched. */
    public static boolean outside(WorldBorder border, ChunkPos pos) {
        return pos.getMaxBlockX() + 1.0 <= border.getMinX() || pos.getMinBlockX() >= border.getMaxX()
                || pos.getMaxBlockZ() + 1.0 <= border.getMinZ() || pos.getMinBlockZ() >= border.getMaxZ();
    }

    public static boolean disposable(Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel serverLevel)) return false;
        var chunk = serverLevel.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk != null && transientChunk(chunk);
    }

    public static boolean returnFromFarlands(ServerPlayer player) {
        var data = (FarlandsPlayer) player;
        if (!data.dodo$leftInFarlands() && !(enabled() && (disposable(player.level(), player.blockPosition())
                || outside(player.level().getWorldBorder(), new ChunkPos(player.blockPosition()))))) return false;
        var level = player.level().getServer().overworld();
        var spawn = level.getRespawnData();
        var pos = player.adjustSpawnLocation(level, spawn.pos());
        player.stopRiding();
        player.teleportTo(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, Set.of(), spawn.yaw(), spawn.pitch(), true);
        data.dodo$setLeftInFarlands(false);
        player.sendSystemMessage(Component.literal("Error: Unable to load your spawn location. You have been returned to the world spawn.").withStyle(ChatFormatting.RED));
        return true;
    }

    @Override public void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> { LEDGERS.clear(); lastEnabled = enabled(); });
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents.LOAD.register((server, level) -> load(level));
        ServerChunkEvents.CHUNK_UNLOAD.register(FarlandsFeature::unload);
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> returnFromFarlands(handler.player));
        ServerLifecycleEvents.BEFORE_SAVE.register((server, flush, force) -> {
            for (ServerLevel level : server.getAllLevels()) save(level);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> LEDGERS.clear());
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            boolean active = enabled();
            if (active != lastEnabled) {
                for (var player : server.getPlayerList().getPlayers())
                    player.connection.send(new ClientboundInitializeBorderPacket(player.level().getWorldBorder()));
                lastEnabled = active;
            }
            int budget = PLACEMENTS_PER_TICK;
            for (var entry : LEDGERS.entrySet()) {
                if (!active || budget <= 0) break;
                budget -= rebuild(entry.getKey(), entry.getValue(), budget);
            }
        });
    }

    /** Hash once per column; layered overhangs require no 3D noise or neighbor chunks. */
    public static int top(long seed, int x, int z, int minY, int height) {
        long h = seed ^ (long) Math.floorDiv(x, 4) * 341873128712L ^ (long) Math.floorDiv(z, 4) * 132897987541L;
        h = (h ^ h >>> 33) * 0xff51afd7ed558ccdL;
        return Math.min(minY + height - 33, Math.max(minY + 40, 100 + (int) (h & 127)));
    }

    public static void generate(ServerLevel level, ChunkAccess chunk) {
        var material = level.dimension().equals(Level.NETHER) ? Blocks.NETHERRACK.defaultBlockState()
                : level.dimension().equals(Level.END) ? Blocks.END_STONE.defaultBlockState() : Blocks.STONE.defaultBlockState();
        int bottom = chunk.getMinY();
        int floor = Math.min(bottom + chunk.getHeight() - 1, Math.max(bottom + 8, 63));
        var pos = new BlockPos.MutableBlockPos();
        for (int x = chunk.getPos().getMinBlockX(); x <= chunk.getPos().getMaxBlockX(); x++) {
            for (int z = chunk.getPos().getMinBlockZ(); z <= chunk.getPos().getMaxBlockZ(); z++) {
                int top = top(level.getSeed(), x, z, bottom, chunk.getHeight());
                boolean pillar = Math.floorMod(x, 8) < 3 || Math.floorMod(z, 8) < 3;
                for (int y = bottom; y <= top; y++) {
                    if (y > floor && !pillar && Math.floorMod(y - floor, 24) > 4) continue;
                    chunk.setBlockState(pos.set(x, y, z), y == bottom ? Blocks.BEDROCK.defaultBlockState() : material);
                }
            }
        }
        net.minecraft.world.level.levelgen.Heightmap.primeHeightmaps(chunk,
                EnumSet.allOf(net.minecraft.world.level.levelgen.Heightmap.Types.class));
    }

    /** Called for every successful block change, including commands, pistons and multi-block items. */
    public static void changed(LevelChunk chunk, BlockPos pos, BlockState before, BlockState after) {
        if (!transientChunk(chunk) || before == null || before == after || !(chunk.getLevel() instanceof ServerLevel level)) return;
        var ledger = LEDGERS.computeIfAbsent(level, key -> new Ledger());
        var positions = ledger.placed.computeIfAbsent(chunk, key -> new HashSet<>());
        if (after.isAir()) positions.remove(pos);
        else positions.add(pos.immutable());
        if (positions.isEmpty()) ledger.placed.remove(chunk);
    }

    private static Block snapshot(LevelChunk chunk, BlockPos pos) {
        BlockState state = chunk.getBlockState(pos);
        var entity = chunk.getBlockEntity(pos);
        return new Block(state, entity == null ? null : entity.saveWithFullMetadata(chunk.getLevel().registryAccess()));
    }

    /** Project onto the closest exterior edge chunk, retaining the coordinate along that edge. */
    public static ChunkPos edge(WorldBorder border, ChunkPos source) {
        int left = (int) Math.floor(border.getMinX() / 16.0) - 1;
        int right = (int) Math.ceil(border.getMaxX() / 16.0);
        int north = (int) Math.floor(border.getMinZ() / 16.0) - 1;
        int south = (int) Math.ceil(border.getMaxZ() / 16.0);
        long dx = Math.min(Math.abs((long) source.x - left), Math.abs((long) source.x - right));
        long dz = Math.min(Math.abs((long) source.z - north), Math.abs((long) source.z - south));
        if (dx <= dz) return new ChunkPos(Math.abs((long) source.x - left) <= Math.abs((long) source.x - right) ? left : right,
                Math.clamp(source.z, north + 1, south - 1));
        return new ChunkPos(Math.clamp(source.x, left + 1, right - 1),
                Math.abs((long) source.z - north) <= Math.abs((long) source.z - south) ? north : south);
    }

    public static void unload(ServerLevel level, LevelChunk chunk) {
        var ledger = LEDGERS.get(level);
        if (ledger == null) return;
        var positions = ledger.placed.remove(chunk);
        if (positions == null) return;
        var blocks = new ArrayList<Block>();
        for (var pos : positions) {
            Block block = snapshot(chunk, pos);
            if (!block.state.isAir()) blocks.add(block);
        }
        Collections.shuffle(blocks);
        if (!blocks.isEmpty()) ledger.pending.computeIfAbsent(edge(level.getWorldBorder(), chunk.getPos()).toLong(), key -> new ArrayDeque<>()).addAll(blocks);
    }

    private static int rebuild(ServerLevel level, Ledger ledger, int budget) {
        int used = 0;
        int scanned = 0;
        var deferred = new LinkedHashMap<Long, ArrayDeque<Block>>();
        // Never load chunks to build a pile. Search at most 16 pending piles per tick.
        int checked = 0;
        for (var iterator = ledger.pending.entrySet().iterator(); iterator.hasNext() && used < budget && scanned < 4096 && checked++ < 16;) {
            var entry = iterator.next();
            iterator.remove();
            var cp = new ChunkPos(entry.getKey());
            var target = edge(level.getWorldBorder(), cp);
            if (!target.equals(cp)) {
                ledger.cursors.remove(entry.getKey());
                deferred.computeIfAbsent(target.toLong(), key -> new ArrayDeque<>()).addAll(entry.getValue());
                continue;
            }
            var chunk = level.getChunkSource().getChunkNow(cp.x, cp.z);
            if (chunk == null || !transientChunk(chunk)) {
                deferred.computeIfAbsent(entry.getKey(), key -> new ArrayDeque<>()).addAll(entry.getValue());
                continue;
            }
            int slots = 16 * 16 * chunk.getHeight();
            int cursor = ledger.cursors.getOrDefault(entry.getKey(), 0);
            int attempts = 0;
            for (; attempts < slots && scanned < 4096 && used < budget && !entry.getValue().isEmpty(); attempts++, scanned++, cursor = (cursor + 1) % slots) {
                int slot = cursor;
                int column = slot & 255;
                int x = cp.getMinBlockX() + (column & 15), z = cp.getMinBlockZ() + (column >> 4);
                int y = top(level.getSeed(), x, z, chunk.getMinY(), chunk.getHeight()) + 1 + slot / 256;
                if (y >= chunk.getMinY() + chunk.getHeight()) continue;
                var pos = new BlockPos(x, y, z);
                if (!chunk.getBlockState(pos).isAir()) continue;
                Block block = entry.getValue().peekFirst();
                // Quiet placement preserves unsupported blocks and avoids cascading updates.
                if (!level.setBlock(pos, block.state, 2 | 16)) continue;
                entry.getValue().removeFirst();
                if (block.entity != null) {
                    var entity = BlockEntity.loadStatic(pos, block.state, block.entity.copy(), level.registryAccess());
                    if (entity != null) chunk.addAndRegisterBlockEntity(entity);
                }
                used++;
            }
            if (entry.getValue().isEmpty()) ledger.cursors.remove(entry.getKey());
            else {
                ledger.cursors.put(entry.getKey(), cursor);
                deferred.computeIfAbsent(entry.getKey(), key -> new ArrayDeque<>()).addAll(entry.getValue());
            }
        }
        deferred.forEach((target, blocks) -> ledger.pending.merge(target, blocks, (existing, added) -> {
            existing.addAll(added);
            return existing;
        }));
        return used;
    }

    private static Path file(ServerLevel level) {
        var id = level.dimension().identifier();
        return level.getServer().getWorldPath(LevelResource.ROOT).resolve("dodosmp-farlands")
                .resolve(id.getNamespace()).resolve(id.getPath() + ".nbt");
    }

    private static void encode(ListTag list, long target, Block block) {
        var tag = new CompoundTag();
        tag.putLong("edge", target);
        tag.put("state", NbtUtils.writeBlockState(block.state));
        if (block.entity != null) tag.put("entity", block.entity);
        list.add(tag);
    }

    private static void save(ServerLevel level) {
        var ledger = LEDGERS.get(level);
        if (ledger == null) return;
        var list = new ListTag();
        ledger.pending.forEach((target, blocks) -> blocks.forEach(block -> encode(list, target, block)));
        // Snapshot live player blocks as relocation entries too, so restart regenerates terrain.
        ledger.placed.forEach((chunk, positions) -> {
            long target = edge(level.getWorldBorder(), chunk.getPos()).toLong();
            for (var pos : positions) {
                Block block = snapshot(chunk, pos);
                if (!block.state.isAir()) encode(list, target, block);
            }
        });
        var root = new CompoundTag();
        root.put("blocks", list);
        Path path = file(level), temp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            Files.createDirectories(path.getParent());
            NbtIo.writeCompressed(root, temp);
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.io.IOException exception) {
            DodosmpPlugin.LOGGER.error("Could not save Farlands player blocks", exception);
        }
    }

    private static void load(ServerLevel level) {
        var ledger = new Ledger();
        LEDGERS.put(level, ledger);
        Path path = file(level);
        if (!Files.exists(path)) return;
        try {
            var root = NbtIo.readCompressed(path, NbtAccounter.create(64L * 1024 * 1024));
            var blocks = new ArrayList<CompoundTag>();
            for (var tag : root.getListOrEmpty("blocks")) if (tag instanceof CompoundTag block) blocks.add(block);
            Collections.shuffle(blocks);
            for (var block : blocks) {
                var state = NbtUtils.readBlockState(level.registryAccess().lookupOrThrow(Registries.BLOCK), block.getCompoundOrEmpty("state"));
                if (!state.isAir()) ledger.pending.computeIfAbsent(block.getLongOr("edge", 0), key -> new ArrayDeque<>())
                        .add(new Block(state, block.getCompound("entity").orElse(null)));
            }
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("Cannot read Farlands block ledger " + path, exception);
        }
    }
}

package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.farlands.TransientChunk;
import dodo.dodosmpplugin.farlands.FarlandsPlayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.levelgen.Heightmap;
import java.util.*;

public final class FarlandsTests {
    @GameTest
    public void workerLoadsLeaveVanillaCacheUntouched(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(FarlandsFeature.ID);
        var level = test.getLevel();
        var border = level.getWorldBorder();
        double size = border.getSize(), cx = border.getCenterX(), cz = border.getCenterZ();
        var map = level.getChunkSource().chunkMap;
        var cacheField = ChunkMap.class.getDeclaredField("chunkTypeCache");
        cacheField.setAccessible(true);
        var cache = (it.unimi.dsi.fastutil.longs.Long2ByteMap) cacheField.get(map);
        var before = new it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap(cache);
        var schedule = ChunkMap.class.getDeclaredMethod("scheduleChunkLoad", ChunkPos.class);
        schedule.setAccessible(true);
        try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            config.setEnabled(FarlandsFeature.ID, true);
            border.setCenter(0, 0);
            border.setSize(32);
            // Invoke the actual hook off-thread, as vanilla's generation scheduler does.
            var chunks = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                var result = new ArrayList<ChunkAccess>();
                for (int i = 0; i < 64; i++) {
                    try {
                        var future = (java.util.concurrent.CompletableFuture<?>) schedule.invoke(map, new ChunkPos(20000 + i, 20000));
                        result.add((ChunkAccess) future.join());
                    } catch (ReflectiveOperationException exception) {
                        throw new java.util.concurrent.CompletionException(exception);
                    }
                }
                return result;
            }, worker).join();
            test.assertTrue(chunks.size() == 64 && chunks.stream().allMatch(chunk -> chunk instanceof ProtoChunk
                    && FarlandsFeature.transientChunk(chunk)), "Worker loads create disposable protochunks");
            test.assertTrue(cache.equals(before), "Worker loads must not modify the main-thread-only chunk type cache");
        } finally {
            border.setCenter(cx, cz);
            border.setSize(size);
            config.setEnabled(FarlandsFeature.ID, enabled);
        }
        test.succeed();
    }

    @GameTest
    public void disposableTerrainLootRelocationAndRejoin(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(FarlandsFeature.ID);
        var level = test.getLevel();
        var border = level.getWorldBorder();
        double size = border.getSize(), cx = border.getCenterX(), cz = border.getCenterZ();
        var map = level.getChunkSource().chunkMap;
        var ledgers = FarlandsFeature.class.getDeclaredField("LEDGERS");
        ledgers.setAccessible(true);
        @SuppressWarnings("unchecked")
        var allLedgers = (Map<net.minecraft.server.level.ServerLevel, Object>) ledgers.get(null);
        Object previousLedger = allLedgers.remove(level);
        try {
            config.setEnabled(FarlandsFeature.ID, true);
            border.setCenter(160000, 160000);
            border.setSize(32);
            test.assertFalse(FarlandsFeature.outside(border, new ChunkPos(10000, 10000)), "Interior chunk stays ordinary");
            test.assertTrue(FarlandsFeature.outside(border, new ChunkPos(10001, 10000)), "Exterior chunk is disposable");
            test.assertTrue(border.isWithinBounds(new BlockPos(170000, 64, 170000)), "Border permits travel");
            test.assertTrue(border.getCollisionShape().isEmpty(), "Border has no collision wall");
            test.assertTrue(new ClientboundInitializeBorderPacket(border).getNewSize() == WorldBorder.MAX_SIZE, "Client initial border hidden");
            test.assertTrue(new ClientboundSetBorderSizePacket(border).getSize() == WorldBorder.MAX_SIZE, "Client size updates hidden");
            test.assertTrue(new ClientboundSetBorderLerpSizePacket(border).getNewSize() == WorldBorder.MAX_SIZE, "Client interpolation hidden");

            var chunk = level.getChunk(10001, 10000);
            test.assertTrue(FarlandsFeature.transientChunk(chunk), "Real world-generation pipeline inherits transient flag");
            var base = new BlockPos(chunk.getPos().getMinBlockX(), 64, chunk.getPos().getMinBlockZ());
            test.assertTrue(chunk.getBlockState(base).is(Blocks.STONE), "Generated pillar is solid");
            test.assertTrue(chunk.hasPrimedHeightmap(Heightmap.Types.MOTION_BLOCKING), "Heightmap prepared before lighting");
            test.assertTrue(Block.getDrops(Blocks.STONE.defaultBlockState(), level, base, null).isEmpty(), "Natural stone gives no loot");
            var barrelPos = base.atY(250);
            level.setBlock(barrelPos, Blocks.BARREL.defaultBlockState(), 2);
            var barrel = (BarrelBlockEntity) level.getBlockEntity(barrelPos);
            barrel.setItem(0, new ItemStack(Items.DIAMOND, 7));
            var goldPos = barrelPos.east();
            level.setBlock(goldPos, Blocks.GOLD_BLOCK.defaultBlockState(), 2);
            test.assertTrue(Block.getDrops(Blocks.GOLD_BLOCK.defaultBlockState(), level, goldPos, null).isEmpty(), "Placed gold also gives no loot");
            var area = new net.minecraft.world.phys.AABB(base).inflate(20);
            int drops = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area).size();
            Block.popResource(level, base, new ItemStack(Items.STONE));
            net.minecraft.world.Containers.dropContents(level, barrelPos, barrel);
            test.assertTrue(level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area).size() == drops,
                    "Direct block and container drop paths spawn no items");

            var save = ChunkMap.class.getDeclaredMethod("save", ChunkAccess.class);
            save.setAccessible(true);
            test.assertFalse((boolean) save.invoke(map, chunk), "Farlands never enters region serialization");
            config.setEnabled(FarlandsFeature.ID, false);
            chunk.markUnsaved();
            test.assertFalse((boolean) save.invoke(map, new ImposterProtoChunk(chunk, false)), "Feature toggle and imposter cannot save disposable terrain");
            test.assertTrue(new ClientboundSetBorderSizePacket(border).getSize() == 32, "Disabling restores vanilla border packets");
            config.setEnabled(FarlandsFeature.ID, true);

            FarlandsFeature.unload(level, chunk);
            // Simulate fresh terrain after unload without retaining any placed block states.
            chunk.setBlockState(barrelPos, Blocks.AIR.defaultBlockState(), 0);
            chunk.setBlockState(goldPos, Blocks.AIR.defaultBlockState(), 0);
            Object ledger = allLedgers.get(level);
            var rebuild = Arrays.stream(FarlandsFeature.class.getDeclaredMethods()).filter(m -> m.getName().equals("rebuild")).findFirst().orElseThrow();
            rebuild.setAccessible(true);
            test.assertTrue((int) rebuild.invoke(null, level, ledger, 1) == 1, "Rebuilding obeys its per-tick placement budget");
            test.assertTrue((int) rebuild.invoke(null, level, ledger, 128) == 1, "Remaining block stays queued for the next tick");
            int gold = 0, barrels = 0;
            for (int x = base.getX(); x < base.getX() + 16; x++) for (int z = base.getZ(); z < base.getZ() + 16; z++) {
                for (int y = 100; y < 256; y++) {
                    var pos = new BlockPos(x, y, z);
                    if (chunk.getBlockState(pos).is(Blocks.GOLD_BLOCK)) gold++;
                    if (chunk.getBlockState(pos).is(Blocks.BARREL)) {
                        barrels++;
                        var restored = (BarrelBlockEntity) chunk.getBlockEntity(pos);
                        test.assertTrue(restored.getItem(0).is(Items.DIAMOND) && restored.getItem(0).getCount() == 7, "Container contents survive relocation");
                    }
                }
            }
            test.assertTrue(gold == 1 && barrels == 1, "Relocation preserves exact block counts");

            var player = test.makeMockServerPlayerInLevel();
            player.setPos(base.getX() + 0.5, 250, base.getZ() + 0.5);
            test.assertTrue(FarlandsFeature.returnFromFarlands(player), "Rejoining from Farlands returns to spawn");
            var spawn = level.getServer().overworld().getRespawnData().pos();
            test.assertTrue(player.level() == level.getServer().overworld() && player.blockPosition().distSqr(spawn) < 4096,
                    "Player is at world spawn rather than personal bed");
            ((FarlandsPlayer) player).dodo$setLeftInFarlands(true);
            config.setEnabled(FarlandsFeature.ID, false);
            test.assertTrue(FarlandsFeature.returnFromFarlands(player), "Saved logout marker survives disabling or moving the border");
            test.assertFalse(((FarlandsPlayer) player).dodo$leftInFarlands(), "Marker clears after returning");
            config.setEnabled(FarlandsFeature.ID, true);

            var saveLedger = FarlandsFeature.class.getDeclaredMethod("save", net.minecraft.server.level.ServerLevel.class);
            saveLedger.setAccessible(true);
            saveLedger.invoke(null, level);
            var ledgerFile = FarlandsFeature.class.getDeclaredMethod("file", net.minecraft.server.level.ServerLevel.class);
            ledgerFile.setAccessible(true);
            var data = net.minecraft.nbt.NbtIo.readCompressed((java.nio.file.Path) ledgerFile.invoke(null, level), net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            test.assertTrue(data.size() == 1 && data.getListOrEmpty("blocks").size() == 2,
                    "Restart ledger stores only the two player blocks and no generated terrain; got " + data.getListOrEmpty("blocks").size());

            var schedule = ChunkMap.class.getDeclaredMethod("scheduleChunkLoad", ChunkPos.class);
            schedule.setAccessible(true);
            var future = (java.util.concurrent.CompletableFuture<?>) schedule.invoke(map, chunk.getPos());
            var fresh = (ChunkAccess) future.join();
            test.assertTrue(fresh instanceof ProtoChunk && FarlandsFeature.transientChunk(fresh), "Reload creates a fresh transient protochunk");
            FarlandsFeature.generate(level, fresh);
            test.assertTrue(fresh.getBlockState(base).is(Blocks.STONE) && fresh.getBlockState(barrelPos).isAir(), "Terrain regenerates with no historical placements");
        } finally {
            border.setCenter(cx, cz);
            border.setSize(size);
            config.setEnabled(FarlandsFeature.ID, enabled);
            allLedgers.remove(level);
            if (previousLedger != null) allLedgers.put(level, previousLedger);
        }
        test.succeed();
    }

    @GameTest
    public void fractionalBordersAndNegativeEdges(GameTestHelper test) {
        var border = new WorldBorder();
        border.setCenter(-4.25, 2.5);
        border.setSize(33);
        for (int x = -6; x <= 6; x++) for (int z = -6; z <= 6; z++) {
            var chunk = new ChunkPos(x, z);
            if (!FarlandsFeature.outside(border, chunk)) continue;
            var target = FarlandsFeature.edge(border, chunk);
            test.assertTrue(FarlandsFeature.outside(border, target), "Projected edge must be wholly exterior even at negative fractional borders");
        }
        test.succeed();
    }
}

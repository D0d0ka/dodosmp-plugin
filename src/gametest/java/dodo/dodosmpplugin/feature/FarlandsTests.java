package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.farlands.TransientChunk;
import dodo.dodosmpplugin.farlands.FarlandsPlayer;
import dodo.dodosmpplugin.farlands.FarlandsTerrain;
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
    public void bandsRepeatOnEverySide(GameTestHelper test) {
        var border = new WorldBorder();
        border.setCenter(0, 0);
        border.setSize(32);
        int[] depths = {0, 15, 16, 31, 32, 47, 48, 63, 64, 79, 80, 95, 96, 127, 128, 159, 160};
        for (int depth : depths) {
            var expected = FarlandsTerrain.Layer.values()[(depth / 16) % 5];
            for (var pos : List.of(new ChunkPos(1 + depth, 0), new ChunkPos(-2 - depth, 0),
                    new ChunkPos(0, 1 + depth), new ChunkPos(0, -2 - depth), new ChunkPos(1 + depth, -2 - depth))) {
                test.assertTrue(FarlandsTerrain.layer(border, pos) == expected, "Bands repeat symmetrically at depth " + depth + " on " + pos);
            }
        }
        border.setCenter(-4.25, 2.5);
        border.setSize(33);
        test.assertTrue(FarlandsTerrain.layer(border, new ChunkPos(-3, 0)) == FarlandsTerrain.Layer.CLASSIC,
                "Fractional negative border starts with the classic band");
        test.assertTrue(FarlandsTerrain.layer(border, new ChunkPos(-19, 0)) == FarlandsTerrain.Layer.PILLARS,
                "Fractional negative border advances after 256 blocks");
        test.succeed();
    }

    @GameTest
    public void terrainAndBuildingsRegenerateDeterministically(GameTestHelper test) {
        var level = test.getLevel();
        var border = level.getWorldBorder();
        double size = border.getSize(), cx = border.getCenterX(), cz = border.getCenterZ();
        try {
            border.setCenter(0, 0);
            border.setSize(32);
            var classic = generated(level, new ChunkPos(1, 0));
            int holes = 0, tall = 0, grass = 0;
            var pos = new BlockPos.MutableBlockPos();
            for (int x = 16; x < 32; x++) for (int z = 0; z < 16; z++) {
                for (int y = 64; y < 288; y++) {
                    var state = classic.getBlockState(pos.set(x, y, z));
                    if (state.isAir() && y < 180) holes++;
                    if (!state.isAir() && y > 190) tall++;
                    if (state.is(Blocks.GRASS_BLOCK)) grass++;
                }
            }
            test.assertTrue(holes > 0 && tall > 0 && grass > 0, "Classic band has tall porous cliffs and grass-covered tops");
            test.assertTrue(fingerprint(classic) == fingerprint(generated(level, classic.getPos())), "Classic terrain regenerates exactly");
            var pillars = generated(level, new ChunkPos(17, 0));
            for (int x = pillars.getPos().getMinBlockX(); x <= pillars.getPos().getMaxBlockX(); x++) for (int z = 0; z < 16; z++) {
                int top = FarlandsFeature.top(level.getSeed(), x, z, pillars.getMinY(), pillars.getHeight());
                boolean pillar = Math.floorMod(x, 8) < 3 || Math.floorMod(z, 8) < 3;
                for (int y = 64; y < 288; y++) {
                    boolean expected = y <= top && (pillar || Math.floorMod(y - 63, 24) <= 4);
                    test.assertTrue(!pillars.getBlockState(pos.set(x, y, z)).isAir() == expected, "Pillar band preserves the previous pattern");
                }
            }
            var sites = new EnumMap<FarlandsTerrain.Structure, ChunkPos>(FarlandsTerrain.Structure.class);
            for (int x = 33; x < 49; x++) for (int z = -24; z <= 24; z++) {
                var cp = new ChunkPos(x, z);
                var kind = FarlandsTerrain.structure(level.getSeed(), cp);
                sites.putIfAbsent(kind, cp);
            }
            test.assertTrue(sites.size() == FarlandsTerrain.Structure.values().length, "Sideways band contains all seven building types and empty sites");
            for (var entry : sites.entrySet()) {
                var chunk = generated(level, entry.getValue());
                test.assertTrue(FarlandsTerrain.layer(border, chunk.getPos()) == FarlandsTerrain.Layer.SIDEWAYS, "Structures stay in the sideways band");
                var marker = switch (entry.getKey()) {
                    case HOUSE -> Blocks.OAK_DOOR;
                    case TOWER -> Blocks.STONE_BRICKS;
                    case RUIN -> Blocks.CHISELED_STONE_BRICKS;
                    case LIBRARY -> Blocks.LECTERN;
                    case WORKSHOP -> Blocks.SMITHING_TABLE;
                    case CHAPEL -> Blocks.PURPLE_STAINED_GLASS;
                    case GREENHOUSE -> Blocks.POTTED_FERN;
                    case NONE -> Blocks.OAK_DOOR;
                };
                int markers = 0;
                for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = chunk.getMinY(); y < chunk.getMinY() + chunk.getHeight(); y++) {
                    pos.set(chunk.getPos().getMinBlockX() + x, y, chunk.getPos().getMinBlockZ() + z);
                    if (chunk.getBlockState(pos).is(marker)) markers++;
                }
                test.assertTrue(entry.getKey() == FarlandsTerrain.Structure.NONE ? markers == 0 : markers > 0,
                        "Generated building matches site type " + entry.getKey());
                test.assertTrue(chunk.getBlockEntitiesPos().isEmpty() == (entry.getKey() == FarlandsTerrain.Structure.NONE),
                        "Furnished buildings have initialized furniture block entities");
                for (var furniturePos : chunk.getBlockEntitiesPos()) {
                    var entity = chunk.getBlockEntity(furniturePos);
                    test.assertTrue(entity != null && entity.getBlockState().hasBlockEntity(), "Furniture is initialized at its actual position");
                    if (entity instanceof net.minecraft.world.Container inventory) {
                        for (int slot = 0; slot < inventory.getContainerSize(); slot++) test.assertTrue(inventory.getItem(slot).isEmpty(), "Natural storage starts empty");
                    }
                }
                if (entry.getKey() == FarlandsTerrain.Structure.NONE) {
                    assertFloatingSlices(test, chunk);
                }
                test.assertTrue(fingerprint(chunk) == fingerprint(generated(level, chunk.getPos())), "Sideways terrain and furnishings regenerate exactly");
            }
        } finally {
            border.setCenter(cx, cz);
            border.setSize(size);
        }
        test.succeed();
    }

    private static void assertFloatingSlices(GameTestHelper test, ChunkAccess chunk) {
        int maxSegments = 0, longRows = 0;
        var pos = new BlockPos.MutableBlockPos();
        // Trees and building platforms never touch these X edges.
        for (int lx : new int[]{0, 15}) for (int z = 0; z < 16; z++) {
            int segments = 0, run = 0;
            for (int y = chunk.getMinY() + 1; y < chunk.getMinY() + chunk.getHeight(); y++) {
                boolean solid = !chunk.getBlockState(pos.set(chunk.getPos().getMinBlockX() + lx, y, chunk.getPos().getMinBlockZ() + z)).isAir();
                if (solid) {
                    if (run == 0) segments++;
                    run++;
                    test.assertTrue(run <= 5, "Floating strips have thin cross-sections, without vertical walls or a filled base");
                } else run = 0;
            }
            maxSegments = Math.max(maxSegments, segments);
        }
        for (int z = 0; z < 16; z++) for (int y = chunk.getMinY() + 1; y < chunk.getMinY() + chunk.getHeight(); y++) {
            boolean continuous = true;
            for (int x = 0; x < 16; x++) {
                if (chunk.getBlockState(pos.set(chunk.getPos().getMinBlockX() + x, y, chunk.getPos().getMinBlockZ() + z)).isAir()) {
                    continuous = false; break;
                }
            }
            if (continuous) longRows++;
        }
        test.assertTrue(maxSegments >= 3 && longRows >= 10, "Stacked strips extend horizontally with large open gaps between them");
    }

    @GameTest
    public void floatingSlicesHaveTreesAndVines(GameTestHelper test) {
        var level = test.getLevel();
        var border = level.getWorldBorder();
        double size = border.getSize(), cx = border.getCenterX(), cz = border.getCenterZ();
        try {
            border.setCenter(0, 0); border.setSize(32);
            boolean found = false;
            for (int x = 33; x < 49 && !found; x++) for (int z = -4; z < 4 && !found; z++) {
                var chunk = generated(level, new ChunkPos(x, z));
                boolean leaves = false, vines = false;
                for (var section : chunk.getSections()) {
                    leaves |= section.getStates().maybeHas(state -> state.is(Blocks.OAK_LEAVES));
                    vines |= section.getStates().maybeHas(state -> state.is(Blocks.VINE));
                }
                if (leaves && vines) {
                    found = true;
                    test.assertTrue(fingerprint(chunk) == fingerprint(generated(level, chunk.getPos())), "Trees and vines regenerate deterministically");
                }
            }
            test.assertTrue(found, "Third band includes leafy trees with hanging vines");
        } finally {
            border.setCenter(cx, cz); border.setSize(size);
        }
        test.succeed();
    }

    @GameTest
    public void fifthBandRepeatsTerracesAndChannels(GameTestHelper test) {
        var level = test.getLevel();
        var border = level.getWorldBorder();
        double size = border.getSize(), cx = border.getCenterX(), cz = border.getCenterZ();
        try {
            border.setCenter(0, 0); border.setSize(32);
            var chunks = new ProtoChunk[8];
            for (int i = 0; i < chunks.length; i++) {
                var cp = new ChunkPos(65 + i, 0);
                test.assertTrue(FarlandsTerrain.layer(border, cp) == FarlandsTerrain.Layer.TERRACES, "Fifth band contains the terrace grid");
                chunks[i] = generated(level, cp);
                test.assertTrue(chunks[i].getBlockEntitiesPos().isEmpty(), "Terraces need no block entities");
            }
            int water = 0, min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
            var heights = new HashSet<Integer>();
            for (int x = 0; x < 64; x++) for (int z = 0; z < 16; z++) {
                var a = chunks[x >> 4];
                var b = chunks[4 + (x >> 4)];
                int y = a.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z);
                int repeated = b.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z);
                test.assertTrue(y == repeated, "Stepped triangles repeat every 64 blocks across chunk boundaries");
                var state = a.getBlockState(new BlockPos(a.getPos().getMinBlockX() + (x & 15), y, z));
                test.assertTrue(state.is(Blocks.WATER) || state.is(Blocks.GRASS_BLOCK), "Fifth band uses grassy terraces and water channels");
                if (state.is(Blocks.WATER)) water++;
                min = Math.min(min, y); max = Math.max(max, y); heights.add(y);
            }
            test.assertTrue(water > 0 && max - min >= 32 && heights.size() >= 6, "Deep turquoise channels separate many stepped ridge heights");
            test.assertTrue(fingerprint(chunks[0]) == fingerprint(generated(level, chunks[0].getPos())), "Terrace grid regenerates identically");
        } finally {
            border.setCenter(cx, cz); border.setSize(size);
        }
        test.succeed();
    }

    @GameTest
    public void randomBandPreservesPillarGeometry(GameTestHelper test) {
        var level = test.getLevel();
        var border = level.getWorldBorder();
        double size = border.getSize(), cx = border.getCenterX(), cz = border.getCenterZ();
        try {
            border.setCenter(0, 0); border.setSize(32);
            var cp = new ChunkPos(49, 0);
            test.assertTrue(FarlandsTerrain.layer(border, cp) == FarlandsTerrain.Layer.RANDOM, "Fourth band uses random blocks");
            var random = generated(level, cp);
            test.assertTrue(fingerprint(random) == fingerprint(generated(level, cp)), "Random block selection is deterministic on regeneration");
            border.setCenter(512, 0);
            test.assertTrue(FarlandsTerrain.layer(border, cp) == FarlandsTerrain.Layer.PILLARS, "Control has identical coordinates in the second band");
            var pillars = generated(level, cp);
            var types = new HashSet<net.minecraft.world.level.block.Block>();
            var pos = new BlockPos.MutableBlockPos();
            for (int x = cp.getMinBlockX(); x <= cp.getMaxBlockX(); x++) for (int z = 0; z < 16; z++)
                for (int y = random.getMinY(); y < random.getMinY() + random.getHeight(); y++) {
                    pos.set(x, y, z);
                    var state = random.getBlockState(pos);
                    test.assertTrue(state.isAir() == pillars.getBlockState(pos).isAir(), "Random band preserves every pillar and opening");
                    if (!state.isAir()) {
                        types.add(state.getBlock());
                        test.assertFalse(state.hasBlockEntity() || state.isRandomlyTicking() || state.isSignalSource()
                                || state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock, "Random terrain is stable and has no active machinery");
                    }
                }
            test.assertTrue(types.size() > 100 && random.getBlockEntitiesPos().isEmpty(), "Random band has a broad palette without block entity overhead");
        } finally {
            border.setCenter(cx, cz); border.setSize(size);
        }
        test.succeed();
    }

    private static ProtoChunk generated(net.minecraft.server.level.ServerLevel level, ChunkPos pos) {
        var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
        ((TransientChunk) chunk).dodo$setFarlands(true);
        FarlandsFeature.generate(level, chunk);
        return chunk;
    }

    private static long fingerprint(ChunkAccess chunk) {
        long result = 1;
        var pos = new BlockPos.MutableBlockPos();
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = chunk.getMinY(); y < chunk.getMinY() + chunk.getHeight(); y++) {
            pos.set(chunk.getPos().getMinBlockX() + x, y, chunk.getPos().getMinBlockZ() + z);
            result = result * 31 + chunk.getBlockState(pos).hashCode();
        }
        return result;
    }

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
            var base = new BlockPos(chunk.getPos().getMinBlockX(), 59, chunk.getPos().getMinBlockZ());
            test.assertTrue(chunk.getBlockState(base).is(Blocks.STONE), "Generated foundation is solid");
            test.assertTrue(chunk.hasPrimedHeightmap(Heightmap.Types.MOTION_BLOCKING), "Heightmap prepared before lighting");
            test.assertTrue(Block.getDrops(Blocks.STONE.defaultBlockState(), level, base, null).isEmpty(), "Natural stone gives no loot");
            var barrelPos = base.atY(chunk.getMinY() + chunk.getHeight() - 2);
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
                for (int y = chunk.getMinY(); y < chunk.getMinY() + chunk.getHeight(); y++) {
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

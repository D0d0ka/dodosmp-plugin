package dodo.dodosmpplugin.antixray;

import com.mojang.authlib.GameProfile;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.antixray.mixin.TrackingTestAccessor;
import dodo.dodosmpplugin.feature.AntiXrayFeature;
import dodo.dodosmpplugin.mixin.AntiXrayChunkDataAccessor;
import dodo.dodosmpplugin.mixin.AntiXrayTrackedEntityAccessor;
import io.netty.channel.ChannelFutureListener;
import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.waypoints.Waypoint;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.BitSet;

public final class AntiXrayTests {
    @GameTest(maxTicks = 200)
    public void openSkyBenchmark(GameTestHelper test) throws java.io.IOException {
        String label = System.getProperty("dodosmp.antixray.benchmark");
        if (label == null) {
            test.succeed();
            return;
        }
        ServerLevel level = test.getLevel();
        BlockPos origin = test.absolutePos(BlockPos.ZERO).offset(512, 0, 512);
        ChunkPos center = new ChunkPos(origin);
        for (int dx = 0; dx <= 8; dx++) {
            LevelChunk chunk = level.getChunk(center.x + dx, center.z);
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                level.setBlock(new BlockPos(chunk.getPos().getMinBlockX() + x, 63, chunk.getPos().getMinBlockZ() + z),
                        Blocks.GRASS_BLOCK.defaultBlockState(), 2);
            }
        }
        var observer = observer(level, new BlockPos(center.getMinBlockX() + 8, 68, center.getMinBlockZ() + 8));
        var view = AntiXrayFeature.view(observer.player);
        List<Double> chunkMs = new ArrayList<>();
        for (int dx : new int[]{0, 2, 4, 8}) {
            AntiXrayFeature.resetBudgets();
            var original = chunkPacket(level, level.getChunk(center.x + dx, center.z));
            long start = System.nanoTime();
            test.assertTrue(view.filter(original) != null, "Chunk must be delivered safely");
            chunkMs.add((System.nanoTime() - start) / 1_000_000.0);
        }
        long start = System.nanoTime();
        double maxRefresh = 0;
        for (int tick = 0; tick < 30; tick++) {
            AntiXrayFeature.resetBudgets();
            long begin = System.nanoTime();
            view.prepareTick();
            view.refresh(begin + 2_000_000);
            maxRefresh = Math.max(maxRefresh, (System.nanoTime() - begin) / 1_000_000.0);
        }
        double refreshMs = (System.nanoTime() - start) / 1_000_000.0;
        String json = "{\"chunkMs\":" + chunkMs + ",\"refresh30Ms\":" + refreshMs + ",\"maxRefreshMs\":" + maxRefresh + "}";
        java.nio.file.Path directory = java.nio.file.Path.of(System.getProperty("dodosmp.antixray.benchmark-dir"));
        java.nio.file.Files.createDirectories(directory);
        java.nio.file.Files.writeString(directory.resolve(label + ".json"), json);
        System.out.println("[AntiXrayBenchmark] " + label + " " + json);
        test.succeed();
    }

    @GameTest
    public void rayTraversal(GameTestHelper test) {
        VisibilityRay.Occlusion empty = (x, y, z) -> false;
        test.assertTrue(VisibilityRay.clear(.5, .5, .5, 6.5, .5, .5, empty), "Open axial ray");
        test.assertFalse(VisibilityRay.clear(.5, .5, .5, 6.5, .5, .5, (x, y, z) -> x == 3), "Wall blocks ray");
        test.assertFalse(VisibilityRay.clear(-.5, -2.5, -.5, -6.5, -2.5, -.5,
                (x, y, z) -> x == -3), "Negative coordinates must floor correctly");
        test.assertTrue(VisibilityRay.clear(.5, .5, .5, .8, .8, .8, (x, y, z) -> true), "Observer's own cell");
        test.assertTrue(VisibilityRay.clear(.5, .5, .5, 2.5, .5, .5, (x, y, z) -> x == 0), "Target surface is visible");
        test.assertFalse(VisibilityRay.clear(.5, .5, .5, 4.5, 4.5, .5,
                (x, y, z) -> x == 1 && y == 0), "Diagonal corner cannot bypass a sealed wall");
        test.assertTrue(VisibilityRay.clear(-16, 0, 0, -31.5, 0, 0, empty), "Exact negative chunk boundary terminates");
        test.succeed();
    }

    @GameTest
    public void heightLayers(GameTestHelper test) {
        test.assertTrue(PlayerVisibility.cover(-64, -64).is(Blocks.BEDROCK), "Bottom bedrock");
        test.assertTrue(PlayerVisibility.cover(-60, -64).is(Blocks.BEDROCK), "Five bedrock layers");
        test.assertTrue(PlayerVisibility.cover(-59, -64).is(Blocks.DEEPSLATE), "Deepslate begins above bedrock");
        test.assertTrue(PlayerVisibility.cover(-1, -64).is(Blocks.DEEPSLATE), "Negative Y deepslate");
        test.assertTrue(PlayerVisibility.cover(0, -64).is(Blocks.STONE), "Stone begins at zero");
        test.assertTrue(PlayerVisibility.cover(59, -64).is(Blocks.STONE), "Last stone layer");
        test.assertTrue(PlayerVisibility.cover(60, -64).is(Blocks.DIRT), "Dirt begins at 60");
        test.assertTrue(PlayerVisibility.cover(62, -64).is(Blocks.DIRT), "Last dirt layer");
        test.assertTrue(PlayerVisibility.cover(63, -64).is(Blocks.GRASS_BLOCK), "Grass at sea level");
        test.assertTrue(PlayerVisibility.cover(64, -64).isAir(), "Air above sea level");
        test.assertTrue(PlayerVisibility.cover(0, 0).is(Blocks.BEDROCK), "Custom dimension minimum");
        test.succeed();
    }

    @GameTest
    public void rayWorkLimit(GameTestHelper test) {
        VisibilityBudget budget = new VisibilityBudget();
        budget.reset(1_000_000_000L, 64, 100);
        test.assertTrue(budget.start(Long.MAX_VALUE), "Budget starts");
        boolean stopped = false;
        try {
            VisibilityRay.clear(.5, .5, .5, 1_000_000.5, .5, .5, (x, y, z) -> { budget.visit(); return false; });
        } catch (VisibilityBudget.Exhausted exhausted) {
            stopped = true;
        } finally { budget.finish(); }
        test.assertTrue(stopped && budget.totalSteps() == 65, "Long ray stops at its voxel-work limit");
        budget.reset(0, 100, 100);
        test.assertFalse(budget.start(Long.MAX_VALUE), "Expired allowance cannot start more work");
        test.succeed();
    }

    @GameTest
    public void opaquePlaneNeedsCompleteCoverage(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(1, 1, 3));
        int x = (observer.player.blockPosition().getX() & ~15) + 48;
        int z = observer.player.blockPosition().getZ() & ~15;
        test.assertTrue(new PlayerVisibility(observer.player).sectionHidden(x, -32, z) == PlayerVisibility.Result.HIDDEN,
                "Complete opaque plane can hide a whole distant section");
        arena.open();
        test.assertTrue(new PlayerVisibility(observer.player).sectionHidden(x, -32, z) == PlayerVisibility.Result.VISIBLE,
                "Doorway prevents whole-section occlusion; individual cells still need visibility checks");
        test.succeed();
    }

    @GameTest
    public void stationaryEntityCache(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(1, 1, 3));
        var view = AntiXrayFeature.view(observer.player);
        view.filter(chunkPacket(arena.level, arena.level.getChunkAt(arena.chest)));
        List<ArmorStand> targets = new ArrayList<>();
        for (int i = 0; i < 197; i++) {
            var target = new ArmorStand(arena.level, arena.base.getX() + 5.5, arena.base.getY() + 1, arena.base.getZ() + 2.5);
            targets.add(target);
            test.assertFalse(view.canSeeEntity(target), "Hidden entity stays hidden");
        }
        long steps = AntiXrayFeature.entityBudget().totalSteps();
        for (int repeat = 0; repeat < 20; repeat++) for (ArmorStand target : targets) view.canSeeEntity(target);
        test.assertTrue(AntiXrayFeature.entityBudget().totalSteps() == steps, "197 unchanged entities reuse visibility proofs");
        arena.level.setBlock(arena.ore, Blocks.GOLD_ORE.defaultBlockState(), 3);
        for (ArmorStand target : targets) view.canSeeEntity(target);
        test.assertTrue(AntiXrayFeature.entityBudget().totalSteps() == steps, "Changing opaque material does not invalidate entity sight");
        targets.getFirst().setPos(arena.base.getX() + 1.5, arena.base.getY() + 1, arena.base.getZ() + 2.5);
        test.assertTrue(view.canSeeEntity(targets.getFirst()), "Moving entity invalidates its cached result");
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void lightPacketsNeverTraceRaysAndIdleStops(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(1, 1, 3));
        var view = AntiXrayFeature.view(observer.player);
        LevelChunk chunk = arena.level.getChunkAt(arena.chest);
        view.filter(chunkPacket(arena.level, chunk));
        long steps = AntiXrayFeature.blockBudget().totalSteps();
        for (int i = 0; i < 32; i++) {
            test.assertTrue(view.filter(new ClientboundLightUpdatePacket(chunk.getPos(), arena.level.getLightEngine(), null, null)) != null,
                    "Light update remains available");
        }
        test.assertTrue(AntiXrayFeature.blockBudget().totalSteps() == steps, "Light packet storm performs ZERO visibility rays");
        for (int i = 0; i < 300 && view.hasPendingWork(); i++) {
            grantTestWork(); view.prepareTick(); view.refresh(Long.MAX_VALUE);
        }
        test.assertFalse(view.hasPendingWork(), "Stable view finishes its pending work");
        steps = AntiXrayFeature.blockBudget().totalSteps();
        for (int i = 0; i < 30; i++) { grantTestWork(); view.prepareTick(); view.refresh(Long.MAX_VALUE); }
        test.assertTrue(AntiXrayFeature.blockBudget().totalSteps() == steps, "Idle view does no repeated block scans");
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void exhaustedWorkHidesAndResumes(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(4, 1, 1));
        var view = AntiXrayFeature.view(observer.player);
        AntiXrayFeature.blockBudget().reset(0, 0, 0);
        var initial = (ClientboundLevelChunkWithLightPacket) view.filter(chunkPacket(arena.level, arena.level.getChunkAt(arena.chest)));
        test.assertTrue(read(arena.level, initial, arena.chest).is(Blocks.DEEPSLATE), "No allowance sends safe cover, never raw data");
        for (int i = 0; i < 300 && !hasState(observer.connection.packets, arena.chest, Blocks.CHEST.defaultBlockState()); i++) {
            AntiXrayFeature.blockBudget().reset(1_000_000_000L, 1_000, 128);
            long steps = AntiXrayFeature.blockBudget().totalSteps(), cells = AntiXrayFeature.blockBudget().totalCells();
            view.prepareTick(); view.refresh(Long.MAX_VALUE);
            test.assertTrue(AntiXrayFeature.blockBudget().totalSteps() - steps <= 1_001, "Resumed work respects global ray limit");
            test.assertTrue(AntiXrayFeature.blockBudget().totalCells() - cells <= 128, "Resumed work respects cell limit");
        }
        test.assertTrue(hasState(observer.connection.packets, arena.chest, Blocks.CHEST.defaultBlockState()),
                "A deferred visible chest is eventually restored instead of restarting the whole scan");
        grantTestWork();
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void doorsWindowsAndChunkBatches(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(1, 1, 3));
        BlockPos door = arena.base.offset(3, 1, 3);
        BlockState lower = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST);
        arena.level.setBlock(door, lower, 3);
        arena.level.setBlock(door.above(), lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER), 3);
        test.assertFalse(new PlayerVisibility(observer.player).block(arena.chest.getX(), arena.chest.getY(), arena.chest.getZ()),
                "Closed opaque door conceals chest");
        arena.level.setBlock(door, lower.setValue(BlockStateProperties.OPEN, true), 3);
        arena.level.setBlock(door.above(), lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER)
                .setValue(BlockStateProperties.OPEN, true), 3);
        test.assertTrue(new PlayerVisibility(observer.player).block(arena.chest.getX(), arena.chest.getY(), arena.chest.getZ()),
                "Open door reveals chest");
        arena.level.setBlock(door, Blocks.GLASS.defaultBlockState(), 3);
        arena.level.setBlock(door.above(), Blocks.GLASS.defaultBlockState(), 3);
        test.assertTrue(new PlayerVisibility(observer.player).block(arena.chest.getX(), arena.chest.getY(), arena.chest.getZ()),
                "Transparent window reveals chest");
        var sender = new PlayerChunkSender(false);
        ChunkPos center = observer.player.chunkPosition();
        for (int dx = 0; dx < 4; dx++) sender.markChunkPendingToSend(arena.level.getChunk(center.x + dx, center.z));
        sender.sendNextChunks(observer.player);
        long count = observer.connection.packets.stream().filter(ClientboundLevelChunkWithLightPacket.class::isInstance).count();
        test.assertTrue(count > 0 && count <= 1, "Chunk batches limit synchronous masking work");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void chunkPrivacyAndPlayerIsolation(GameTestHelper test) {
        Arena arena = new Arena(test);
        var a = observer(arena.level, arena.base.offset(1, 1, 3));
        var b = observer(arena.level, arena.base.offset(4, 1, 1));
        LevelChunk chunk = arena.level.getChunkAt(arena.chest);
        var original = chunkPacket(arena.level, chunk);
        long start = System.nanoTime();
        var hidden = (ClientboundLevelChunkWithLightPacket) AntiXrayFeature.filter(a.player, original);
        grantTestWork();
        var visible = (ClientboundLevelChunkWithLightPacket) AntiXrayFeature.filter(b.player, original);
        System.out.println("[AntiXrayTests] Two player chunk masks: " + (System.nanoTime() - start) / 1_000_000 + " ms");
        test.assertTrue(read(arena.level, hidden, arena.chest).is(Blocks.DEEPSLATE), "Hidden chest is cover");
        test.assertTrue(read(arena.level, hidden, arena.air).is(Blocks.DEEPSLATE), "Hidden room air is filled");
        test.assertTrue(read(arena.level, hidden, arena.ore).is(Blocks.DEEPSLATE), "Hidden ore is cover");
        test.assertTrue(read(arena.level, visible, arena.chest).is(Blocks.CHEST), "Other observer sees real chest");
        test.assertTrue(read(arena.level, original, arena.chest).is(Blocks.CHEST), "Shared original packet is untouched");
        test.assertTrue(arena.level.getBlockState(arena.ore).is(Blocks.DIAMOND_ORE), "Real world is untouched");
        test.assertTrue(tags(hidden).isEmpty(), "Hidden block entity NBT is absent");
        test.assertFalse(tags(visible).isEmpty(), "Visible block entity NBT is retained");
        var section = readSection(arena.level, hidden, arena.level.getSectionIndex(arena.ore.getY()));
        test.assertFalse(section.getStates().maybeHas(state -> state.is(Blocks.DIAMOND_ORE) || state.is(Blocks.CHEST)),
                "Hidden states must also be absent from the serialized palette");
        BlockPos room = arena.base.offset(1, 2, 3);
        LevelChunk roomChunk = arena.level.getChunkAt(room);
        grantTestWork();
        var roomPacket = roomChunk.getPos().equals(chunk.getPos()) ? hidden
                : (ClientboundLevelChunkWithLightPacket) AntiXrayFeature.filter(a.player, chunkPacket(arena.level, roomChunk));
        test.assertTrue(read(arena.level, roomPacket, room).isAir(), "Observer's room remains air");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void updatesBundlesAndMiningReveal(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(1, 1, 3));
        var view = AntiXrayFeature.view(observer.player);
        view.filter(chunkPacket(arena.level, arena.level.getChunkAt(arena.chest)));
        var original = new ClientboundBlockUpdatePacket(arena.chest, Blocks.CHEST.defaultBlockState());
        // Use the real packet listener to test the send interception as well.
        observer.player.connection.send(original);
        var hidden = (ClientboundBlockUpdatePacket) observer.connection.packets.getLast();
        test.assertTrue(hidden.getBlockState().is(Blocks.DEEPSLATE), "Single block update stays masked");
        test.assertTrue(original.getBlockState().is(Blocks.CHEST), "Original block packet untouched");
        var section = SectionPos.of(arena.ore);
        var changed = new ShortOpenHashSet();
        changed.add(SectionPos.sectionRelativePos(arena.ore));
        var multi = new ClientboundSectionBlocksUpdatePacket(section, changed,
                arena.level.getChunkAt(arena.ore).getSection(arena.level.getSectionIndex(arena.ore.getY())));
        LevelChunk oreChunk = arena.level.getChunkAt(arena.ore);
        if (!oreChunk.getPos().equals(arena.level.getChunkAt(arena.chest).getPos())) {
            test.assertTrue(view.filter(multi) == null, "Unreceived chunks cannot disclose section changes");
            view.filter(chunkPacket(arena.level, oreChunk));
        }
        var maskedMulti = (ClientboundSectionBlocksUpdatePacket) view.filter(multi);
        maskedMulti.runUpdates((pos, state) -> test.assertTrue(state.is(Blocks.DEEPSLATE), "Multi update stays masked"));
        var chestTag = ClientboundBlockEntityDataPacket.create(arena.level.getBlockEntity(arena.chest));
        test.assertTrue(view.filter(chestTag) == null, "Hidden block entity update is dropped");
        var bundle = new ClientboundBundlePacket(List.of(original, chestTag));
        var maskedBundle = (ClientboundBundlePacket) view.filter(bundle);
        int size = 0;
        for (var child : maskedBundle.subPackets()) {
            size++;
            test.assertTrue(child instanceof ClientboundBlockUpdatePacket update && update.getBlockState().is(Blocks.DEEPSLATE),
                    "Bundled update cannot bypass masking");
        }
        test.assertTrue(size == 1, "Hidden NBT is removed from bundle");
        arena.open();
        observer.connection.packets.clear();
        for (int i = 0; i < 80; i++) {
            grantTestWork();
            view.prepareTick();
            view.refresh(System.nanoTime() + 1_000_000_000L);
        }
        test.assertTrue(hasState(observer.connection.packets, arena.chest, Blocks.CHEST.defaultBlockState()),
                "Mining a doorway reveals the real chest through a section update");
        test.assertTrue(observer.connection.packets.stream().anyMatch(ClientboundBlockEntityDataPacket.class::isInstance),
                "Revealing sends the block entity NBT again");
        arena.close();
        observer.connection.packets.clear();
        for (int i = 0; i < 80; i++) {
            grantTestWork();
            view.prepareTick();
            view.refresh(System.nanoTime() + 1_000_000_000L);
        }
        test.assertTrue(hasState(observer.connection.packets, arena.chest, Blocks.DEEPSLATE.defaultBlockState()),
                "Closing the doorway masks previously visible blocks again");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void entityTrackingAndToggle(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(1, 1, 3));
        observer.player.setChunkTrackingView(ChunkTrackingView.of(new ChunkPos(arena.chest), 4));
        ArmorStand stand = new ArmorStand(arena.level, arena.base.getX() + 5.5, arena.base.getY() + 1, arena.base.getZ() + 2.5);
        stand.setNoGravity(true);
        arena.level.addFreshEntity(stand);
        Object tracker = ((TrackingTestAccessor) arena.level.getChunkSource().chunkMap).dodo$entities().get(stand.getId());
        test.assertTrue(tracker != null, "Entity tracker exists");
        var access = (AntiXrayTrackedEntityAccessor) tracker;
        access.dodo$updatePlayers(List.of(observer.player));
        test.assertFalse(hasSpawn(observer.connection.packets, stand.getId()), "Hidden entity is never spawned on client");
        arena.open();
        access.dodo$updatePlayers(List.of(observer.player));
        test.assertTrue(hasSpawn(observer.connection.packets, stand.getId()), "Visible entity is paired automatically");
        observer.connection.packets.clear();
        arena.close();
        access.dodo$updatePlayers(List.of(observer.player));
        test.assertTrue(observer.connection.packets.stream().anyMatch(ClientboundRemoveEntitiesPacket.class::isInstance),
                "Occluded entity is removed from client tracking");
        try {
            DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, false);
            observer.connection.packets.clear();
            access.dodo$updatePlayers(List.of(observer.player));
            test.assertTrue(hasSpawn(observer.connection.packets, stand.getId()), "Disable restores vanilla tracking");
            var original = chunkPacket(arena.level, arena.level.getChunkAt(arena.chest));
            test.assertTrue(AntiXrayFeature.filter(observer.player, original) == original, "Disabled chunks pass unchanged");
        } finally {
            DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, true);
            stand.discard();
        }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void forgetAndRefreshToggle(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(1, 1, 3));
        var view = AntiXrayFeature.view(observer.player);
        LevelChunk chunk = arena.level.getChunkAt(arena.chest);
        view.filter(chunkPacket(arena.level, chunk));
        try {
            DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, false);
            view.prepareTick();
            view.refresh(System.nanoTime() + 1_000_000_000L);
            var unmasked = (ClientboundLevelChunkWithLightPacket) observer.connection.packets.getLast();
            test.assertTrue(read(arena.level, unmasked, arena.chest).is(Blocks.CHEST), "Disable resends received chunks");
            DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, true);
            view.prepareTick();
            view.refresh(System.nanoTime() + 1_000_000_000L);
            var masked = (ClientboundLevelChunkWithLightPacket) observer.connection.packets.getLast();
            test.assertTrue(read(arena.level, masked, arena.chest).is(Blocks.DEEPSLATE), "Enable masks received chunks again");
            var forget = new ClientboundForgetLevelChunkPacket(chunk.getPos());
            test.assertTrue(view.filter(forget) == forget, "Unload is passed through");
            test.assertTrue(view.filter(new ClientboundBlockUpdatePacket(arena.chest, Blocks.CHEST.defaultBlockState())) == null,
                    "Updates for forgotten chunks cannot disclose data");
        } finally {
            DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, true);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void lightAndVisualEventPrivacy(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(1, 1, 3));
        BlockPos visibleTorch = arena.base.offset(1, 1, 2);
        BlockPos hiddenTorch = arena.base.offset(5, 1, 1);
        arena.level.setBlock(visibleTorch, Blocks.TORCH.defaultBlockState(), 3);
        arena.level.setBlock(hiddenTorch, Blocks.TORCH.defaultBlockState(), 3);
        test.succeedWhen(() -> {
            grantTestWork();
            var view = AntiXrayFeature.view(observer.player);
            LevelChunk chunk = arena.level.getChunkAt(hiddenTorch);
            LevelChunk visibleChunk = arena.level.getChunkAt(visibleTorch);
            view.filter(chunkPacket(arena.level, visibleChunk));
            var maskedChunk = (ClientboundLevelChunkWithLightPacket) view.filter(chunkPacket(arena.level, chunk));
            var original = new ClientboundLightUpdatePacket(chunk.getPos(), arena.level.getLightEngine(), null, null);
            var masked = (ClientboundLightUpdatePacket) view.filter(original);
            var originalVisible = new ClientboundLightUpdatePacket(visibleChunk.getPos(), arena.level.getLightEngine(), null, null);
            var maskedVisible = (ClientboundLightUpdatePacket) view.filter(originalVisible);
            test.assertTrue(blockLight(arena.level, original.getLightData(), hiddenTorch) > 0, "Test torch actually emits light");
            test.assertTrue(blockLight(arena.level, masked.getLightData(), hiddenTorch) == 0, "Hidden light source is concealed");
            test.assertTrue(blockLight(arena.level, maskedVisible.getLightData(), visibleTorch)
                    == blockLight(arena.level, originalVisible.getLightData(), visibleTorch), "Visible torch light is preserved");
            test.assertTrue(blockLight(arena.level, maskedChunk.getLightData(), hiddenTorch) == 0, "Initial chunk light is concealed too");
            BitSet sections = (BitSet) masked.getLightData().getBlockYMask().clone();
            sections.or(masked.getLightData().getEmptyBlockYMask());
            test.assertTrue(sections.cardinality() == arena.level.getSectionsCount() + 2,
                    "Section presence must not disclose hidden light sources");
            test.assertTrue(view.filter(new ClientboundLevelEventPacket(2001, arena.ore, 1, false)) == null,
                    "Hidden block break particles cannot disclose block IDs");
            test.assertTrue(view.filter(new ClientboundBlockEventPacket(arena.chest, Blocks.CHEST, 1, 1)) == null,
                    "Hidden chest animations are suppressed");
            test.succeed();
        });
    }

    @GameTest(maxTicks = 100)
    public void locatorBarPrivacy(GameTestHelper test) {
        Arena arena = new Arena(test);
        var observer = observer(arena.level, arena.base.offset(1, 1, 3));
        var view = AntiXrayFeature.view(observer.player);
        ArmorStand stand = new ArmorStand(arena.level, arena.base.getX() + 5.5, arena.base.getY() + 1, arena.base.getZ() + 2.5);
        stand.setNoGravity(true);
        arena.level.addFreshEntity(stand);
        var waypoint = ClientboundTrackedWaypointPacket.addWaypointPosition(stand.getUUID(), Waypoint.Icon.NULL, stand.blockPosition());
        test.assertTrue(view.filter(waypoint) == null, "Locator bar must not disclose a hidden entity's coordinates");
        arena.open();
        view.prepareTick();
        test.assertTrue(observer.connection.packets.getLast() instanceof ClientboundTrackedWaypointPacket track
                && ((Enum<?>) track.operation()).name().equals("TRACK"), "Visible waypoint is restored");
        arena.close();
        view.prepareTick();
        test.assertTrue(observer.connection.packets.getLast() instanceof ClientboundTrackedWaypointPacket remove
                && ((Enum<?>) remove.operation()).name().equals("UNTRACK"), "Previously visible waypoint is removed behind wall");
        try {
            DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, false);
            view.prepareTick();
            test.assertTrue(observer.connection.packets.getLast() instanceof ClientboundTrackedWaypointPacket track
                    && ((Enum<?>) track.operation()).name().equals("TRACK"), "Disable restores vanilla locator bar");
        } finally {
            DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, true);
            stand.discard();
        }
        test.succeed();
    }

    private static Observer observer(ServerLevel level, BlockPos pos) {
        grantTestWork();
        GameProfile profile = new GameProfile(UUID.randomUUID(), "AntiXrayTest");
        var player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        var connection = new RecordingConnection();
        new ServerGamePacketListenerImpl(level.getServer(), connection, player, CommonListenerCookie.createInitial(profile, false));
        player.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        return new Observer(player, connection);
    }

    private static void grantTestWork() {
        // Functional tests control their allowance; budget tests below use the
        // actual production limits and also exercise exhaustion explicitly.
        AntiXrayFeature.blockBudget().reset(1_000_000_000L, 1_000_000, 10_000);
        AntiXrayFeature.entityBudget().reset(1_000_000_000L, 100_000, 10_000);
    }

    private record Observer(ServerPlayer player, RecordingConnection connection) {}

    private static final class RecordingConnection extends Connection {
        final List<Packet<?>> packets = new ArrayList<>();
        RecordingConnection() { super(PacketFlow.SERVERBOUND); }
        @Override public void send(Packet<?> packet, ChannelFutureListener callback, boolean flush) { packets.add(packet); }
    }

    private static final class Arena {
        final ServerLevel level;
        final BlockPos base, chest, ore, air;
        Arena(GameTestHelper test) {
            level = test.getLevel();
            BlockPos origin = test.absolutePos(BlockPos.ZERO);
            base = new BlockPos(origin.getX(), -32, origin.getZ());
            chest = base.offset(5, 1, 3);
            ore = base.offset(5, 2, 4);
            air = base.offset(4, 2, 3);
            for (int x = 0; x <= 6; x++) for (int y = 0; y <= 4; y++) for (int z = 0; z <= 6; z++) {
                boolean wall = x == 0 || x == 3 || x == 6 || y == 0 || y == 4 || z == 0 || z == 6;
                level.setBlock(base.offset(x, y, z), wall ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState(), 3);
            }
            level.setBlock(chest, Blocks.CHEST.defaultBlockState(), 3);
            level.setBlock(ore, Blocks.DIAMOND_ORE.defaultBlockState(), 3);
        }
        void open() { doorway(Blocks.AIR.defaultBlockState()); }
        void close() { doorway(Blocks.STONE.defaultBlockState()); }
        void doorway(BlockState state) {
            for (int y = 1; y <= 3; y++) for (int z = 2; z <= 4; z++) level.setBlock(base.offset(3, y, z), state, 3);
        }
    }

    private static ClientboundLevelChunkWithLightPacket chunkPacket(ServerLevel level, LevelChunk chunk) {
        return new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null);
    }

    private static BlockState read(ServerLevel level, ClientboundLevelChunkWithLightPacket packet, BlockPos pos) {
        return readSection(level, packet, level.getSectionIndex(pos.getY()))
                .getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
    }

    private static LevelChunkSection readSection(ServerLevel level, ClientboundLevelChunkWithLightPacket packet, int index) {
        var buffer = packet.getChunkData().getReadBuffer();
        var section = new LevelChunkSection(PalettedContainerFactory.create(level.registryAccess()));
        for (int i = 0; i <= index; i++) section.read(buffer);
        return section;
    }

    private static List<Object> tags(ClientboundLevelChunkWithLightPacket packet) {
        return ((AntiXrayChunkDataAccessor) packet.getChunkData()).dodo$getBlockEntities();
    }

    private static int blockLight(ServerLevel level, ClientboundLightUpdatePacketData data, BlockPos pos) {
        int section = level.getSectionIndex(pos.getY()) + 1;
        if (!data.getBlockYMask().get(section)) return 0;
        int array = data.getBlockYMask().get(0, section).cardinality();
        byte[] values = data.getBlockUpdates().get(array);
        int cell = ((pos.getY() & 15) << 8) | ((pos.getZ() & 15) << 4) | (pos.getX() & 15);
        return ((values[cell >> 1] & 255) >> ((cell & 1) * 4)) & 15;
    }

    private static boolean hasState(List<Packet<?>> packets, BlockPos target, BlockState expected) {
        boolean[] found = {false};
        for (Packet<?> packet : packets) {
            if (packet instanceof ClientboundSectionBlocksUpdatePacket update) {
                update.runUpdates((pos, state) -> { if (pos.equals(target) && state == expected) found[0] = true; });
            }
        }
        return found[0];
    }

    private static boolean hasSpawn(List<Packet<?>> packets, int id) {
        for (Packet<?> packet : packets) {
            if (packet instanceof ClientboundAddEntityPacket add && add.getId() == id) return true;
            if (packet instanceof ClientboundBundlePacket bundle) {
                for (var child : bundle.subPackets()) if (child instanceof ClientboundAddEntityPacket add && add.getId() == id) return true;
            }
        }
        return false;
    }
}

package dodo.dodosmpplugin.antixray;

import com.mojang.authlib.GameProfile;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.feature.AntiXrayFeature;
import dodo.dodosmpplugin.mixin.AntiXrayBlockEntityInfoAccessor;
import dodo.dodosmpplugin.mixin.AntiXrayChunkDataAccessor;
import io.netty.channel.ChannelFutureListener;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

public final class AntiXrayTests {
    @GameTest(maxTicks = 100)
    public void farlandsBypassesConcealmentAndToggles(GameTestHelper test) {
        Arena a = new Arena(test, 3, false);
        Observer observer = observer(a.level, a.eye);
        var view = AntiXrayFeature.view(observer.player);
        register(a, view, 0);
        var ordinary = register(a, view, 2);
        test.assertTrue(read(a.level, ordinary, a.chest).is(Blocks.STONE), "Ordinary sealed cave remains concealed");
        var flag = (dodo.dodosmpplugin.farlands.TransientChunk) a.parts[2];
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(AntiXrayFeature.ID);
        flag.dodo$setFarlands(true);
        try {
            var original = packet(a, 2);
            test.assertTrue(view.filter(original) == original, "Farlands chunk packet is unchanged even after an ordinary mask was cached");
            test.assertTrue(hasTag(original, a.chest) && view.shown(a.chest), "Farlands chest and block entity NBT are visible");
            var update = new ClientboundBlockUpdatePacket(a.chest, Blocks.CHEST.defaultBlockState());
            test.assertTrue(view.filter(update) == update, "Farlands block updates stay real");
            var blockEntity = ClientboundBlockEntityDataPacket.create(a.level.getBlockEntity(a.chest));
            test.assertTrue(view.filter(blockEntity) == blockEntity, "Farlands block entity updates are retained");
            var light = uniformLight(a, 2, 11);
            test.assertTrue(view.filter(light) == light, "Farlands lighting is unchanged");
            var entity = new ArmorStand(a.level, a.chest.getX() + .5, a.chest.getY(), a.chest.getZ() + .5);
            test.assertTrue(view.canSeeEntity(entity), "Farlands entities are not concealed");
            config.setEnabled(AntiXrayFeature.ID, false); view.prepareTick();
            config.setEnabled(AntiXrayFeature.ID, true); view.prepareTick();
            test.assertTrue(view.filter(original) == original && view.shown(a.chest), "Anti-xray toggling preserves the Farlands exemption");
        } finally {
            flag.dodo$setFarlands(false);
            config.setEnabled(AntiXrayFeature.ID, enabled);
        }
        test.assertTrue(read(a.level, register(a, view, 2), a.chest).is(Blocks.STONE), "Ordinary chunks still receive concealment");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void connectedSpaceAndSealedFarCave(GameTestHelper test) {
        Arena a = new Arena(test, 3, false);
        Observer observer = observer(a.level, a.eye);
        var view = AntiXrayFeature.view(observer.player);
        ClientboundLevelChunkWithLightPacket root = register(a, view, 0), far = register(a, view, 2);
        register(a, view, 1);
        test.assertTrue(read(a.level, root, a.pocket).is(Blocks.STONE), "An isolated pocket in the camera cube stays hidden");
        test.assertTrue(read(a.level, far, a.chest).is(Blocks.STONE), "A far sealed section remains covered");
        test.assertFalse(hasTag(far, a.chest), "Hidden chest NBT is absent");
        LevelChunkSection section = readSection(a.level, far, a.level.getSectionIndex(82));
        test.assertFalse(section.getStates().maybeHas(state -> state.is(Blocks.CHEST) || state.is(Blocks.DIAMOND_ORE)), "Cover palette has no hidden IDs");
        drain(view);
        test.assertFalse(view.shown(a.chest), "An entire solid middle section stops the visibility graph");
        test.assertFalse(view.shown(a.pocket), "Section publication does not expose a separate room in the same cube");
        a.openMiddle(); drain(view);
        test.assertTrue(view.shown(a.chest), "A tunnel connects and opens the complete far section");
        var published = lastChunk(observer, a.parts[2].getPos());
        test.assertTrue(published != null && read(a.level, published, a.chest).is(Blocks.CHEST), "Complete chunk palettes restore the chest");
        test.assertTrue(hasTag(published, a.chest), "Chest NBT accompanies the atomic reveal");
        test.assertTrue(observer.connection.packets.stream().noneMatch(ClientboundSectionBlocksUpdatePacket.class::isInstance), "Discovery does not stream per-layer block updates");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void elytraSizedCavernPrefetchesBeyond32Blocks(GameTestHelper test) {
        Arena a = new Arena(test, 8, true);
        Observer observer = observer(a.level, a.eye);
        var view = AntiXrayFeature.view(observer.player);
        for (int i = 0; i < a.parts.length; i++) register(a, view, i);
        BlockPos distant = new BlockPos(a.parts[7].getPos().getMinBlockX() + 8, 94, a.z + 8);
        test.assertFalse(view.shown(distant), "Far cave starts hidden");
        for (int tick = 0; tick < 4; tick++) step(view, 64);
        test.assertTrue(view.shown(distant), "Connected cave over 100 blocks away is prefetched before flying there");
        var packet = lastChunk(observer, a.parts[7].getPos());
        var section = readSection(a.level, packet, a.level.getSectionIndex(80));
        for (int cell = 0; cell < 4096; cell++) test.assertTrue(section.getBlockState(cell & 15, cell >> 8, (cell >> 4) & 15).isAir(), "All 4096 cave cells arrive together");
        observer.player.setPos(a.parts[6].getPos().getMinBlockX() + 8.5, 82, a.z + 8.5);
        view.prepareTick();
        test.assertTrue(view.shown(observer.player.blockPosition()), "Flight into the prefetched cave encounters no fake stone cube");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void distantSmallHoleDoesNotRevealWholeCave(GameTestHelper test) {
        Arena a = new Arena(test, 8, false);
        LevelChunk mouthChunk = a.parts[6];
        mouthChunk.getSections()[a.level.getSectionIndex(160)] = new LevelChunkSection(a.factory);
        BlockPos mouth = new BlockPos(mouthChunk.getPos().getMinBlockX() + 8, Arena.SUMMIT, a.z + 8);
        a.level.setBlock(mouth, Blocks.AIR.defaultBlockState(), 2);
        Heightmap.primeHeightmaps(mouthChunk, EnumSet.allOf(Heightmap.Types.class)); SurfaceProfiles.clear();
        Observer observer = observer(a.level, new BlockPos(a.x + 8, 177, a.z + 8));
        var view = AntiXrayFeature.view(observer.player);
        ClientboundLevelChunkWithLightPacket initial = null;
        for (int i = 0; i < 8; i++) {
            var packet = register(a, view, i);
            if (i == 6) initial = packet;
        }
        BlockPos interior = new BlockPos(mouthChunk.getPos().getMinBlockX() + 13, 165, a.z + 13);
        test.assertFalse(view.shown(interior), "Deep interior is initially masked");
        drain(view);
        test.assertTrue(observer.player.blockPosition().distSqr(interior) > 80 * 80, "Observer did not approach the mountain");
        test.assertFalse(view.shown(interior), "A distant one-block skylight does not reveal the cave under the surface");
        var published = lastChunk(observer, mouthChunk.getPos());
        test.assertTrue(read(a.level, published == null ? initial : published, interior).is(Blocks.STONE), "Actual chunk palettes keep the distant cave covered");
        test.assertTrue(view.shown(mouth), "The surface opening itself remains real");
        var lightPacket = (ClientboundLightUpdatePacket) view.filter(uniformLight(a, 6, 11));
        test.assertTrue(light(a.level, lightPacket.getLightData(), interior) == 0, "The occluded cave does not leak lighting");
        ArmorStand mob = new ArmorStand(a.level, interior.getX() + .5, interior.getY(), interior.getZ() + .5);
        test.assertFalse(view.canSeeEntity(mob), "Entities inside the occluded connected cave stay hidden");
        long idle = AntiXrayFeature.discoveryBudget().totalNodes();
        for (int tick = 0; tick < 10; tick++) step(view, 64);
        test.assertTrue(AntiXrayFeature.discoveryBudget().totalNodes() == idle, "Blocked discovery waits for movement or world edits");
        observer.player.setPos(mouth.getX() + .5, 173, mouth.getZ() + .5);
        drain(view);
        test.assertTrue(view.shown(interior), "Entering the cave reveals the current section without per-layer loading");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void frozenLakeKeepsItsWater(GameTestHelper test) {
        Arena a = new Arena(test, 3, false);
        LevelChunk lake = a.parts[2];
        for (int x = 5; x <= 11; x++) for (int z = 5; z <= 11; z++) {
            for (int y = 170; y < 176; y++) a.level.setBlock(new BlockPos(lake.getPos().getMinBlockX() + x, y, a.z + z), Blocks.WATER.defaultBlockState(), 2);
            a.level.setBlock(new BlockPos(lake.getPos().getMinBlockX() + x, 176, a.z + z), Blocks.ICE.defaultBlockState(), 2);
        }
        SurfaceProfiles.clear();
        Observer observer = observer(a.level, new BlockPos(a.x + 8, 178, a.z + 8));
        var view = AntiXrayFeature.view(observer.player); register(a, view, 0);
        var packet = register(a, view, 2);
        BlockPos water = new BlockPos(lake.getPos().getMinBlockX() + 8, 173, a.z + 8);
        test.assertTrue(read(a.level, packet, water).is(Blocks.WATER), "Water below floating ice is not replaced");
        test.assertTrue(read(a.level, packet, water.above(3)).is(Blocks.ICE), "The ice itself remains real");
        test.assertTrue(read(a.level, packet, water.below(10)).is(Blocks.STONE), "Solid terrain below the lake remains concealed");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void materialsPerDimensionAndAdminCommand(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        test.assertTrue(DodoConfig.defaultAntiXrayBlocks().get("minecraft:the_nether").equals("minecraft:netherrack"), "Nether default is netherrack");
        test.assertTrue(DodoConfig.defaultAntiXrayBlocks().get("minecraft:the_end").equals("minecraft:end_stone"), "End default is end stone");
        String old = config.getAntiXrayBlock("minecraft:overworld");
        String nether = config.getAntiXrayBlock("minecraft:the_nether"), end = config.getAntiXrayBlock("minecraft:the_end");
        try {
            config.setAntiXrayBlock("minecraft:the_nether", "minecraft:netherrack"); config.setAntiXrayBlock("minecraft:the_end", "minecraft:end_stone");
            test.assertTrue(new ClientWorldView(observer(test.getLevel().getServer().getLevel(Level.NETHER), BlockPos.ZERO).player).coverBlock().is(Blocks.NETHERRACK), "Actual Nether view uses netherrack");
            test.assertTrue(new ClientWorldView(observer(test.getLevel().getServer().getLevel(Level.END), BlockPos.ZERO).player).coverBlock().is(Blocks.END_STONE), "Actual End view uses end stone");
            var server = test.getLevel().getServer();
            int result = server.getCommands().getDispatcher().execute("dodosmpplugin settings set anti_xray_block minecraft:overworld minecraft:deepslate", server.createCommandSourceStack());
            test.assertTrue(result == 1 && config.getAntiXrayBlock("minecraft:overworld").equals("minecraft:deepslate"), "Namespaced command IDs are parsed and saved");
            Arena a = new Arena(test, 3, false);
            Observer observer = observer(a.level, a.eye); var view = AntiXrayFeature.view(observer.player);
            register(a, view, 0); var masked = register(a, view, 2);
            test.assertTrue(read(a.level, masked, a.chest).is(Blocks.DEEPSLATE), "Configured cover appears in hidden packets");
            config.setAntiXrayBlock("minecraft:overworld", "minecraft:netherrack"); step(view, 64);
            test.assertTrue(view.coverBlock().is(Blocks.NETHERRACK), "Material changes apply to connected players without restart");
            var changed = lastChunk(observer, a.parts[2].getPos());
            test.assertTrue(changed != null && read(a.level, changed, a.chest).is(Blocks.NETHERRACK), "Loaded hidden chunks refresh to the new material");
            result = server.getCommands().getDispatcher().execute("dodosmpplugin settings set anti_xray_block minecraft:overworld minecraft:air", server.createCommandSourceStack());
            test.assertTrue(result == 0 && config.getAntiXrayBlock("minecraft:overworld").equals("minecraft:netherrack"), "Invalid transparent cover does not change settings");
        } finally {
            config.setAntiXrayBlock("minecraft:overworld", old); config.setAntiXrayBlock("minecraft:the_nether", nether); config.setAntiXrayBlock("minecraft:the_end", end); config.save();
        }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void endIslandDoesNotFillTheVoid(GameTestHelper test) {
        ServerLevel end = test.getLevel().getServer().getLevel(Level.END);
        LevelChunk island = new LevelChunk(end, new ChunkPos(0, 0));
        var factory = PalettedContainerFactory.create(end.registryAccess());
        for (int y = 48; y < 96; y += 16) island.getSections()[end.getSectionIndex(y)] = new LevelChunkSection(
                new PalettedContainer<>(Blocks.END_STONE.defaultBlockState(), factory.blockStatesStrategy()), factory.createForBiomes());
        Heightmap.primeHeightmaps(island, EnumSet.allOf(Heightmap.Types.class));
        var mask = SurfaceProfiles.create(end, island);
        test.assertFalse(mask.contains(8, 30, 8), "Void below floating End islands remains air");
        test.assertFalse(mask.contains(8, 48, 8), "Visible island underside is preserved");
        test.assertTrue(mask.contains(8, 64, 8), "End island interiors can still be hidden");
        test.assertFalse(mask.contains(8, 95, 8), "Island summit is real");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void lightAndBlockDataFollowWholeSections(GameTestHelper test) {
        Arena a = new Arena(test, 3, false);
        Observer observer = observer(a.level, a.eye); var view = AntiXrayFeature.view(observer.player);
        registerAll(a, view);
        var source = uniformLight(a, 2, 11);
        var masked = (ClientboundLightUpdatePacket) view.filter(source);
        test.assertTrue(light(a.level, masked.getLightData(), a.chest) == 0, "Unseen cave lights are concealed");
        BlockPos summit = new BlockPos(a.parts[2].getPos().getMinBlockX() + 8, 178, a.z + 8);
        test.assertTrue(light(a.level, masked.getLightData(), summit) == 11, "Surface light is unchanged");
        test.assertTrue(light(a.level, source.getLightData(), a.chest) == 11, "Original arrays remain unchanged");
        var block = new ClientboundBlockUpdatePacket(a.chest, Blocks.CHEST.defaultBlockState());
        observer.player.connection.send(block);
        test.assertTrue(observer.connection.packets.getLast() instanceof ClientboundBlockUpdatePacket hidden && hidden.getBlockState().is(Blocks.STONE), "Send hook hides unseen block changes");
        a.openMiddle(); drain(view);
        var revealed = (ClientboundLightUpdatePacket) view.filter(source);
        test.assertTrue(light(a.level, revealed.getLightData(), a.chest) == 11, "Complete discovered section gets its real light");
        long nodes = AntiXrayFeature.discoveryBudget().totalNodes();
        for (int i = 0; i < 32; i++) view.filter(source);
        test.assertTrue(AntiXrayFeature.discoveryBudget().totalNodes() == nodes, "Light packet storm does not perform discovery");
        ArmorStand mob = new ArmorStand(a.level, a.chest.getX() + .5, 82, a.chest.getZ() + .5);
        test.assertTrue(view.canSeeEntity(mob), "Entities use the published section map");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void sectionBudgetAndIdle(GameTestHelper test) {
        Arena a = new Arena(test, 8, true); Observer observer = observer(a.level, a.eye);
        var view = AntiXrayFeature.view(observer.player); registerAll(a, view);
        BlockPos far = new BlockPos(a.parts[7].getPos().getMinBlockX() + 8, 82, a.z + 8);
        AntiXrayFeature.discoveryBudget().reset(0, 0); view.prepareTick(); view.refresh(Long.MAX_VALUE);
        test.assertFalse(view.shown(far), "Exhausted discovery never sends unknown sections");
        for (int i = 0; i < 100 && view.hasPendingWork(); i++) {
            long before = AntiXrayFeature.discoveryBudget().totalNodes(); step(view, 3);
            test.assertTrue(AntiXrayFeature.discoveryBudget().totalNodes() - before <= 3, "Limit counts whole sections, not block rows");
        }
        test.assertTrue(view.shown(far), "Budgeted graph finishes the far cave");
        drain(view);
        long before = AntiXrayFeature.discoveryBudget().totalNodes();
        for (int i = 0; i < 30; i++) step(view, 64);
        test.assertTrue(AntiXrayFeature.discoveryBudget().totalNodes() == before, "Stationary views do not rescan");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void expiredDeadlineDefersChunkPublication(GameTestHelper test) {
        Arena a = new Arena(test, 3, true);
        Observer observer = observer(a.level, a.eye);
        var view = AntiXrayFeature.view(observer.player);
        registerAll(a, view);
        drain(view);
        var config = DodoConfig.getInstance();
        String old = config.getAntiXrayBlock("minecraft:overworld");
        try {
            config.setAntiXrayBlock("minecraft:overworld",
                    old.equals("minecraft:black_concrete") ? "minecraft:stone" : "minecraft:black_concrete");
            view.prepareTick();
            observer.connection.packets.clear();
            AntiXrayFeature.discoveryBudget().reset(1_000_000_000L, 64);
            view.refresh(0L);
            test.assertTrue(view.hasPendingWork(), "Expired publication stays queued");
            test.assertTrue(observer.connection.packets.isEmpty(), "Expired deadline sends no chunk packets");
            drain(view);
            test.assertTrue(lastChunk(observer, a.parts[2].getPos()) != null,
                    "Deferred chunks publish with the next available budget");
            test.assertTrue(view.shown(a.chest), "Deferral preserves discovered cells");
        } finally {
            config.setAntiXrayBlock("minecraft:overworld", old);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void connectivityCacheAndSurfaceEdits(GameTestHelper test) {
        ServerLevel level = test.getLevel(); var factory = PalettedContainerFactory.create(level.registryAccess());
        var section = new LevelChunkSection(new PalettedContainer<>(Blocks.STONE.defaultBlockState(), factory.blockStatesStrategy()), factory.createForBiomes());
        for (int x = 0; x < 16; x++) section.setBlockState(x, 8, 8, Blocks.AIR.defaultBlockState());
        SectionPos pos = SectionPos.of(0, 0, 0);
        var first = SectionVisibility.get(level, pos, section);
        test.assertTrue(first.component(8 * 256 + 8 * 16) != 0 && first.component(8 * 256 + 8 * 16) == first.component(8 * 256 + 8 * 16 + 15), "Air tunnel connects the exact opposite cells");
        long builds = SectionVisibility.mixedBuilds();
        test.assertTrue(SectionVisibility.get(level, pos, section) == first && SectionVisibility.mixedBuilds() == builds, "Mixed connectivity is shared and cached");
        section.setBlockState(7, 8, 8, Blocks.STONE.defaultBlockState());
        var split = SectionVisibility.get(level, pos, section);
        test.assertTrue(split.component(8 * 256 + 8 * 16) != split.component(8 * 256 + 8 * 16 + 15), "Changed walls invalidate exact components");
        for (Direction face : Direction.values()) for (int slot = 0; slot < 256; slot++) {
            int a = SectionVisibility.faceCell(face, slot), b = SectionVisibility.faceCell(face.getOpposite(), slot);
            test.assertTrue((a & 15) + face.getStepX() == (b & 15) + face.getStepX() * 16
                    && (a >> 8) + face.getStepY() == (b >> 8) + face.getStepY() * 16
                    && ((a >> 4) & 15) + face.getStepZ() == ((b >> 4) & 15) + face.getStepZ() * 16,
                    "All six boundary mappings match exactly at every block position");
        }
        Arena a = new Arena(test, 3, false); Observer observer = observer(level, new BlockPos(a.x + 8, 178, a.z + 8));
        var view = AntiXrayFeature.view(observer.player); registerAll(a, view);
        BlockPos hole = new BlockPos(a.x + 8, 176, a.z + 8);
        for (int dy = 0; dy < 5; dy++) level.setBlock(hole.below(dy), Blocks.AIR.defaultBlockState(), 3);
        step(view, 64);
        test.assertTrue(read(level, lastChunk(observer, a.parts[0].getPos()), hole.below(4)).isAir(), "Surface excavation leaves no phantom stone");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void togglesUnloadsAndPlayerSpecificChunks(GameTestHelper test) {
        Arena a = new Arena(test, 3, false);
        Observer first = observer(a.level, a.eye), second = observer(a.level, a.chest);
        var av = AntiXrayFeature.view(first.player); var bv = AntiXrayFeature.view(second.player);
        var original = packet(a, 2); registerAll(a, av);
        var ah = (ClientboundLevelChunkWithLightPacket) av.filter(original);
        var bh = (ClientboundLevelChunkWithLightPacket) bv.filter(original);
        test.assertTrue(read(a.level, ah, a.chest).is(Blocks.STONE) && read(a.level, bh, a.chest).is(Blocks.CHEST), "The same packet has different private section maps");
        test.assertTrue(read(a.level, original, a.chest).is(Blocks.CHEST), "Original source is unchanged");
        var update = new ClientboundBlockUpdatePacket(a.chest, Blocks.CHEST.defaultBlockState());
        try {
            DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, false); step(av, 64);
            test.assertTrue(av.filter(update) == update, "Disable restores vanilla");
            DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, true); step(av, 64);
            av.filter(new ClientboundForgetLevelChunkPacket(a.parts[2].getPos()));
            test.assertTrue(av.filter(update) == null, "Forgotten chunks cannot receive block information");
        } finally { DodoConfig.getInstance().setEnabled(AntiXrayFeature.ID, true); }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void surfaceCannotRevealSealedRoomsOrBuriedOres(GameTestHelper test) {
        Arena a = new Arena(test, 3, false);
        LevelChunk target = a.parts[2]; int tx = target.getPos().getMinBlockX();
        // The sealed box shares its 16-cube with outdoor air, as real hilltops do.
        for (int y = 177; y <= 187; y++) for (int z = 4; z <= 12; z++) for (int x = 4; x <= 12; x++) {
            boolean wall = y <= 178 || y >= 186 || x <= 5 || x >= 11 || z <= 5 || z >= 11;
            a.level.setBlock(new BlockPos(tx + x, y, a.z + z), (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
        }
        BlockPos chest = new BlockPos(tx + 8, 181, a.z + 8), buried = new BlockPos(tx + 8, 174, a.z + 8);
        a.level.setBlock(chest, Blocks.CHEST.defaultBlockState(), 2);
        a.level.setBlock(buried, Blocks.DIAMOND_ORE.defaultBlockState(), 2);
        SurfaceProfiles.clear();
        Observer observer = observer(a.level, new BlockPos(a.x + 8, 188, a.z + 8));
        var view = AntiXrayFeature.view(observer.player); registerAll(a, view); drain(view);
        var packet = lastChunk(observer, target.getPos());
        test.assertFalse(view.shown(chest), "A surface observer cannot discover a sealed room surrounded by outdoor air");
        test.assertFalse(view.shown(buried), "Outdoor discovery does not reveal buried ores");
        test.assertTrue(read(a.level, packet, chest).is(Blocks.STONE) && read(a.level, packet, buried).is(Blocks.STONE), "Actual published chunk hides room and ore");
        test.assertFalse(hasTag(packet, chest), "Published NBT contains no hidden chest");
        var lightPacket = (ClientboundLightUpdatePacket) view.filter(uniformLight(a, 2, 11));
        test.assertTrue(light(a.level, lightPacket.getLightData(), chest) == 0, "Sealed rooms do not leak light after adjacent discovery");
        ArmorStand mob = new ArmorStand(a.level, chest.getX() + .5, chest.getY(), chest.getZ() + .5);
        test.assertFalse(view.canSeeEntity(mob), "Sealed room entities remain hidden");
        var block = (ClientboundBlockUpdatePacket) view.filter(new ClientboundBlockUpdatePacket(chest, Blocks.CHEST.defaultBlockState()));
        test.assertTrue(block.getBlockState().is(Blocks.STONE), "Incremental updates cannot leak the hidden chest");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void mismatchedFaceOpeningsDoNotConnect(GameTestHelper test) {
        Arena a = new Arena(test, 3, false);
        a.parts[0].getSections()[a.level.getSectionIndex(80)] = a.filled(Blocks.STONE.defaultBlockState());
        for (int x = 0; x < 16; x++) a.level.setBlock(new BlockPos(a.x + x, 83, a.z + 3), Blocks.AIR.defaultBlockState(), 2);
        for (int x = 16; x < 32; x++) a.level.setBlock(new BlockPos(a.x + x, 91, a.z + 11), Blocks.AIR.defaultBlockState(), 2);
        SectionVisibility.clear();
        Observer observer = observer(a.level, new BlockPos(a.x + 8, 82, a.z + 3));
        var view = AntiXrayFeature.view(observer.player); registerAll(a, view); drain(view);
        test.assertFalse(view.shown(a.chest), "Two tunnels touching the same section face at different coordinates are not connected");
        for (int x = 16; x < 32; x++) a.level.setBlock(new BlockPos(a.x + x, 83, a.z + 3), Blocks.AIR.defaultBlockState(), 3);
        drain(view);
        test.assertTrue(view.shown(a.chest), "The exact matching opening reveals the far room");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void hiddenPocketAndOreInsideCameraCube(GameTestHelper test) {
        Arena a = new Arena(test, 3, false);
        BlockPos buried = a.pocket.below();
        a.level.setBlock(buried, Blocks.DIAMOND_ORE.defaultBlockState(), 2);
        Observer observer = observer(a.level, a.eye); var view = AntiXrayFeature.view(observer.player);
        var initial = register(a, view, 0); register(a, view, 1); register(a, view, 2); drain(view);
        test.assertTrue(read(a.level, initial, buried).is(Blocks.STONE), "Initial camera packet conceals ore behind a wall");
        test.assertFalse(view.shown(a.pocket) || view.shown(buried), "Remembered section does not imply remembered hidden cells");
        a.level.setBlock(a.pocket.west(2), Blocks.AIR.defaultBlockState(), 3);
        a.level.setBlock(a.pocket.west(), Blocks.AIR.defaultBlockState(), 3);
        drain(view);
        var packet = lastChunk(observer, a.parts[0].getPos());
        test.assertTrue(read(a.level, packet, a.pocket).isAir(), "Breaking the wall discovers the pocket in a bulk packet");
        test.assertTrue(read(a.level, packet, buried).is(Blocks.DIAMOND_ORE), "An ore becomes real once its face is exposed");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void cliffDoesNotExposeWholeNeighboringColumn(GameTestHelper test) {
        Arena a = new Arena(test, 3, false); int tx = a.parts[2].getPos().getMinBlockX();
        for (int y = 96; y <= 176; y++) for (int z = 0; z < 16; z++) a.level.setBlock(new BlockPos(tx, y, a.z + z), Blocks.AIR.defaultBlockState(), 2);
        BlockPos room = new BlockPos(tx + 2, 130, a.z + 8);
        a.level.setBlock(room, Blocks.CHEST.defaultBlockState(), 2);
        SurfaceProfiles.clear();
        Observer observer = observer(a.level, new BlockPos(a.x + 8, 178, a.z + 8));
        var view = AntiXrayFeature.view(observer.player); register(a, view, 0); register(a, view, 1);
        var initial = register(a, view, 2); drain(view);
        test.assertFalse(view.shown(room), "A low adjacent column does not uncover the mountain interior");
        var published = lastChunk(observer, a.parts[2].getPos());
        test.assertTrue(read(a.level, published == null ? initial : published, room).is(Blocks.STONE), "Cliff publication preserves the one-block wall in front of a hidden chest");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void connectedCaveBehindBendWaitsForMovement(GameTestHelper test) {
        Arena a = new Arena(test, 3, false);
        a.parts[0].getSections()[a.level.getSectionIndex(80)] = a.filled(Blocks.STONE.defaultBlockState());
        for (int x = 0; x <= 23; x++) a.level.setBlock(new BlockPos(a.x + x, 83, a.z + 3), Blocks.AIR.defaultBlockState(), 2);
        for (int z = 3; z <= 11; z++) a.level.setBlock(new BlockPos(a.x + 23, 83, a.z + z), Blocks.AIR.defaultBlockState(), 2);
        for (int x = 23; x < 32; x++) a.level.setBlock(new BlockPos(a.x + x, 83, a.z + 11), Blocks.AIR.defaultBlockState(), 2);
        SectionVisibility.clear();
        Observer observer = observer(a.level, new BlockPos(a.x + 8, 82, a.z + 3));
        var view = AntiXrayFeature.view(observer.player); registerAll(a, view); drain(view);
        test.assertFalse(view.shown(a.chest), "Connectivity around two bends does not reveal the remote cave");
        Observer stationary = observer(a.level, new BlockPos(a.x + 8, 82, a.z + 3));
        var stationaryView = AntiXrayFeature.view(stationary.player); registerAll(a, stationaryView); drain(stationaryView);
        test.assertFalse(stationaryView.shown(a.chest), "The stationary observer starts with the same occluded frontier");
        observer.player.setPos(a.x + 26.5, 82, a.z + 11.5);
        drain(view);
        test.assertTrue(view.shown(a.chest), "Previously occluded frontier is retried when the camera moves around the bend");
        for (int x = 24; x < 32; x++) a.level.setBlock(new BlockPos(a.x + x, 83, a.z + 3), Blocks.AIR.defaultBlockState(), 3);
        drain(stationaryView);
        test.assertTrue(stationaryView.shown(a.chest), "Opening a straight path retries sight without requiring player movement");
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void blackConcreteKeepsMountainExteriorOnInitialPacket(GameTestHelper test) {
        var config = DodoConfig.getInstance(); String old = config.getAntiXrayBlock("minecraft:overworld");
        try {
            config.setAntiXrayBlock("minecraft:overworld", "minecraft:black_concrete");
            Arena a = new Arena(test, 3, false); LevelChunk mountain = a.parts[2]; int tx = mountain.getPos().getMinBlockX();
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                int height = 208 + (x / 4) * 4;
                for (int y = 177; y <= height; y++) {
                    var block = y == height ? Blocks.SNOW_BLOCK : y >= height - 2 ? Blocks.DIRT : Blocks.STONE;
                    mountain.getSection(a.level.getSectionIndex(y)).setBlockState(x, y & 15, z, block.defaultBlockState(), false);
                }
            }
            BlockPos face = new BlockPos(tx, 198, a.z + 8), step = new BlockPos(tx + 4, 210, a.z + 8);
            BlockPos recess = face.below(), ore = face.above(), chest = new BlockPos(tx + 8, 190, a.z + 8);
            a.level.setBlock(recess, Blocks.AIR.defaultBlockState(), 2);
            a.level.setBlock(ore, Blocks.DIAMOND_ORE.defaultBlockState(), 2);
            a.level.setBlock(chest, Blocks.CHEST.defaultBlockState(), 2);
            a.level.setBlock(chest.above(), Blocks.AIR.defaultBlockState(), 2);
            Heightmap.primeHeightmaps(mountain, EnumSet.allOf(Heightmap.Types.class)); SurfaceProfiles.clear();
            Observer observer = observer(a.level, new BlockPos(a.x + 8, 178, a.z + 8)); var view = AntiXrayFeature.view(observer.player);
            register(a, view, 0); register(a, view, 1); var packet = register(a, view, 2);
            test.assertTrue(read(a.level, packet, face).is(Blocks.STONE), "A tall mountain face across a chunk boundary is real immediately");
            test.assertTrue(read(a.level, packet, step).is(Blocks.DIRT), "Stepped slopes retain their exposed side blocks");
            test.assertTrue(read(a.level, packet, new BlockPos(tx + 4, 212, a.z + 8)).is(Blocks.SNOW_BLOCK), "Summit snow stays real");
            test.assertTrue(read(a.level, packet, recess).isAir(), "One exterior layer below an overhang is not filled with concrete");
            test.assertTrue(read(a.level, packet, ore).is(Blocks.DIAMOND_ORE), "An ore face exposed to outside air is real");
            test.assertTrue(read(a.level, packet, chest).is(Blocks.BLACK_CONCRETE)
                    && read(a.level, packet, chest.above()).is(Blocks.BLACK_CONCRETE), "The same packet conceals a sealed room behind the exterior skin");
            test.assertFalse(hasTag(packet, chest), "The mountain's hidden chest NBT is absent");
            var update = new ClientboundBlockUpdatePacket(step, Blocks.DIRT.defaultBlockState());
            test.assertTrue(view.filter(update) == update, "Incremental updates use the same exterior mask");
            var lightPacket = (ClientboundLightUpdatePacket) view.filter(uniformLight(a, 2, 11));
            test.assertTrue(light(a.level, lightPacket.getLightData(), face) == 11
                    && light(a.level, lightPacket.getLightData(), chest) == 0, "Exterior lighting stays real while the mountain interior is darkened");
            test.assertTrue(light(a.level, lightPacket.getLightData(), face.east()) == 0,
                    "Packing an exposed light nibble does not leak into its hidden neighbor");
            test.assertTrue(light(a.level, lightPacket.getLightData(), new BlockPos(tx + 1, 198, a.z)) == 11,
                    "The high light nibble on a different exposed face is preserved");
            // Changing only the neighboring chunk must invalidate the shared skin.
            LevelChunk wall = a.parts[1];
            for (int y = 177; y <= 220; y++) for (int z = 0; z < 16; z++) wall.getSection(a.level.getSectionIndex(y)).setBlockState(15, y & 15, z, Blocks.STONE.defaultBlockState(), false);
            Heightmap.primeHeightmaps(wall, EnumSet.allOf(Heightmap.Types.class));
            SurfaceProfiles.changed(a.level, new BlockPos(tx - 1, 198, a.z + 8), Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState());
            var fresh = AntiXrayFeature.view(observer(a.level, new BlockPos(a.x + 8, 178, a.z + 8)).player);
            register(a, fresh, 0); register(a, fresh, 1); var covered = register(a, fresh, 2);
            test.assertTrue(read(a.level, covered, face).is(Blocks.BLACK_CONCRETE), "A newly covered face is hidden for a fresh observer; stale neighbor skins are not reused");
        } finally { config.setAntiXrayBlock("minecraft:overworld", old); }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void blackConcreteKeepsIceSpikeSides(GameTestHelper test) {
        var config = DodoConfig.getInstance(); String old = config.getAntiXrayBlock("minecraft:overworld");
        try {
            config.setAntiXrayBlock("minecraft:overworld", "minecraft:black_concrete");
            Arena a = new Arena(test, 3, false); LevelChunk spike = a.parts[2]; int tx = spike.getPos().getMinBlockX();
            for (int z = 5; z <= 11; z++) for (int x = 5; x <= 11; x++) {
                int radius = Math.max(Math.abs(x - 8), Math.abs(z - 8)), height = radius <= 1 ? 240 : radius == 2 ? 224 : 208;
                for (int y = 177; y <= height; y++) spike.getSection(a.level.getSectionIndex(y)).setBlockState(x, y & 15, z, Blocks.PACKED_ICE.defaultBlockState(), false);
            }
            for (int y = 177; y <= 248; y++) spike.getSection(a.level.getSectionIndex(y)).setBlockState(13, y & 15, 13, Blocks.ICE.defaultBlockState(), false);
            Heightmap.primeHeightmaps(spike, EnumSet.allOf(Heightmap.Types.class)); SurfaceProfiles.clear();
            Observer observer = observer(a.level, new BlockPos(a.x + 8, 178, a.z + 8)); var view = AntiXrayFeature.view(observer.player);
            register(a, view, 0); register(a, view, 1); var packet = register(a, view, 2);
            test.assertTrue(read(a.level, packet, new BlockPos(tx + 5, 198, a.z + 8)).is(Blocks.PACKED_ICE), "The tall outside of a packed-ice spike is real immediately");
            test.assertTrue(read(a.level, packet, new BlockPos(tx + 6, 220, a.z + 8)).is(Blocks.PACKED_ICE), "Upper spike terraces keep their sides");
            test.assertTrue(read(a.level, packet, new BlockPos(tx + 13, 230, a.z + 13)).is(Blocks.ICE), "A thin translucent ice spike is not turned into black concrete");
            test.assertTrue(read(a.level, packet, new BlockPos(tx + 8, 200, a.z + 8)).is(Blocks.BLACK_CONCRETE), "Solid ice-spike interiors remain hidden");
        } finally { config.setAntiXrayBlock("minecraft:overworld", old); }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void flightBenchmark(GameTestHelper test) throws java.io.IOException {
        String label = System.getProperty("dodosmp.antixray.benchmark"); if (label == null) { test.succeed(); return; }
        Arena a = new Arena(test, 8, true); Observer observer = observer(a.level, a.eye); var view = AntiXrayFeature.view(observer.player);
        long start = System.nanoTime(); registerAll(a, view); double initial = (System.nanoTime() - start) / 1e6;
        long nodes = AntiXrayFeature.discoveryBudget().totalNodes(), builds = SectionVisibility.mixedBuilds();
        start = System.nanoTime(); drain(view); double discovery = (System.nanoTime() - start) / 1e6;
        String json = "{\"eightChunkInitialMs\":" + initial + ",\"connectedDiscoveryMs\":" + discovery
                + ",\"sectionSteps\":" + (AntiXrayFeature.discoveryBudget().totalNodes() - nodes) + ",\"mixedSectionBuilds\":" + (SectionVisibility.mixedBuilds() - builds) + "}";
        var directory = java.nio.file.Path.of(System.getProperty("dodosmp.antixray.benchmark-dir"));
        java.nio.file.Files.createDirectories(directory); java.nio.file.Files.writeString(directory.resolve(label + ".json"), json);
        System.out.println("[AntiXrayBenchmark] " + json); test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void cachedPacketTracksDirectSectionChanges(GameTestHelper test) {
        var config = DodoConfig.getInstance(); String old = config.getAntiXrayBlock("minecraft:overworld");
        try {
            config.setAntiXrayBlock("minecraft:overworld", "minecraft:black_concrete");
            Arena a = new Arena(test, 3, false); exposeNorth(a, 2); Observer observer = observer(a.level, a.eye);
            var view = AntiXrayFeature.view(observer.player); register(a, view, 0); register(a, view, 1);
            var first = register(a, view, 2);
            BlockPos face = new BlockPos(a.parts[2].getPos().getMinBlockX() + 8, 112, a.z);
            test.assertTrue(read(a.level, first, face).is(Blocks.STONE), "Initial cached exterior is stone");
            var section = a.parts[2].getSection(a.level.getSectionIndex(112));
            section.setBlockState(8, 0, 0, Blocks.DIAMOND_ORE.defaultBlockState());
            var second = register(a, view, 2);
            test.assertTrue(read(a.level, second, face).is(Blocks.DIAMOND_ORE), "Even direct section writes invalidate the cached packet section");
            test.assertTrue(read(a.level, first, face).is(Blocks.STONE), "Rebuilding a cache never mutates an earlier player's packet");
            test.assertTrue(read(a.level, second, a.chest).is(Blocks.BLACK_CONCRETE) && !hasTag(second, a.chest), "Cache reuse preserves hidden blocks and NBT");
            // Replacing a section object also invalidates its snapshot.
            var replacement = section.copy(); replacement.setBlockState(8, 0, 0, Blocks.GOLD_ORE.defaultBlockState());
            a.parts[2].getSections()[a.level.getSectionIndex(112)] = replacement;
            test.assertTrue(read(a.level, register(a, view, 2), face).is(Blocks.GOLD_ORE), "Section replacement cannot reuse stale geometry");
        } finally { config.setAntiXrayBlock("minecraft:overworld", old); }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void implicitSkyAndPackedLightMatchVanilla(GameTestHelper test) {
        Arena a = new Arena(test, 3, false); exposeNorth(a, 2); Observer observer = observer(a.level, a.eye);
        var view = AntiXrayFeature.view(observer.player); registerAll(a, view);
        var empty = new ClientboundLightUpdatePacket(a.parts[2].getPos(), a.level.getLightEngine(), new BitSet(), new BitSet());
        var masked = (ClientboundLightUpdatePacket) view.filter(empty);
        int tx = a.parts[2].getPos().getMinBlockX(); var listener = a.level.getLightEngine().getLayerListener(net.minecraft.world.level.LightLayer.SKY);
        for (int cell = 0; cell < 4096; cell++) {
            BlockPos pos = new BlockPos(tx + (cell & 15), 112 + (cell >> 8), a.z + ((cell >> 4) & 15));
            int expected = view.shown(pos) ? listener.getLightValue(pos) : 0;
            test.assertTrue(skyLight(a.level, masked.getLightData(), pos) == expected, "Implicit skylight agrees with vanilla at every visible cell");
        }
        var patterned = uniformLight(a, 2, 0);
        for (byte[] values : patterned.getLightData().getSkyUpdates()) for (int i = 0; i < values.length; i++) values[i] = (byte) ((i * 13 + 7) & 255);
        var packed = (ClientboundLightUpdatePacket) view.filter(patterned);
        for (int cell = 0; cell < 4096; cell++) {
            BlockPos pos = new BlockPos(tx + (cell & 15), 112 + (cell >> 8), a.z + ((cell >> 4) & 15));
            int expected = view.shown(pos) ? skyLight(a.level, patterned.getLightData(), pos) : 0;
            test.assertTrue(skyLight(a.level, packed.getLightData(), pos) == expected, "Packed visible runs preserve both nibbles and mask hidden cells");
        }
        test.succeed();
    }

    /** Optional repeatable benchmark: same packets/world, warmup excluded, no timing assertions. */
    @GameTest(maxTicks = 200)
    public void performanceBenchmark(GameTestHelper test) throws Exception {
        String label = System.getProperty("dodosmp.antixray.benchmark");
        if (label == null) { test.succeed(); return; }
        var directory = java.nio.file.Path.of(System.getProperty("dodosmp.antixray.benchmark-dir"));
        java.nio.file.Files.createDirectories(directory);
        var config = DodoConfig.getInstance(); String old = config.getAntiXrayBlock("minecraft:overworld");
        var report = new java.util.LinkedHashMap<String, Object>();
        var memory = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        memory.setThreadAllocatedMemoryEnabled(true); long thread = Thread.currentThread().threadId();
        Arena a = benchmarkArena(test);
        ClientboundLevelChunkWithLightPacket[] originals = new ClientboundLevelChunkWithLightPacket[8];
        for (int i = 0; i < 8; i++) {
            originals[i] = packet(a, i);
            var target = originals[i].getLightData(); var fixed = uniformLight(a, i, 11).getLightData();
            target.getSkyYMask().clear(); target.getSkyYMask().or(fixed.getSkyYMask());
            target.getBlockYMask().clear(); target.getBlockYMask().or(fixed.getBlockYMask());
            target.getEmptySkyYMask().clear(); target.getEmptyBlockYMask().clear();
            target.getSkyUpdates().clear(); target.getSkyUpdates().addAll(fixed.getSkyUpdates());
            target.getBlockUpdates().clear(); target.getBlockUpdates().addAll(fixed.getBlockUpdates());
        }
        var lightPacket = uniformLight(a, 3, 11);
        try (var recording = new jdk.jfr.Recording()) {
            recording.enable("jdk.ExecutionSample").withPeriod(java.time.Duration.ofMillis(1));
            recording.enable("jdk.ObjectAllocationSample").with("throttle", "200/s"); recording.start();
            for (String material : new String[]{"stone", "black_concrete"}) {
                config.setAntiXrayBlock("minecraft:overworld", "minecraft:" + material);
                String[] names = {"initial8", "discovery8", "resend8", "light32", "idle100"};
                double[][] times = new double[names.length][13], bytes = new double[names.length][13];
                for (int iteration = -5; iteration < 13; iteration++) {
                    Observer observer = observer(a.level, a.eye); var view = AntiXrayFeature.view(observer.player);
                    for (int phase = 0; phase < names.length; phase++) {
                        long allocated = memory.getThreadAllocatedBytes(thread), start = System.nanoTime();
                        switch (phase) {
                            case 0 -> { for (var original : originals) view.filter(original); }
                            case 1 -> drain(view);
                            case 2 -> { for (int i = 0; i < 8; i++) view.filter(originals[3]); }
                            case 3 -> { for (int i = 0; i < 32; i++) view.filter(lightPacket); }
                            case 4 -> { for (int i = 0; i < 100; i++) step(view, 64); }
                        }
                        long elapsed = System.nanoTime() - start, used = memory.getThreadAllocatedBytes(thread) - allocated;
                        if (iteration >= 0) { times[phase][iteration] = elapsed / 1e6; bytes[phase][iteration] = used; }
                    }
                    test.assertTrue(view.shown(new BlockPos(a.parts[7].getPos().getMinBlockX() + 8, 82, a.z + 8)), "Benchmark retains far-cave discovery");
                }
                var metrics = new java.util.LinkedHashMap<String, Object>();
                for (int phase = 0; phase < names.length; phase++) {
                    Arrays.sort(times[phase]); Arrays.sort(bytes[phase]);
                    metrics.put(names[phase], java.util.Map.of("medianMs", times[phase][6], "p95Ms", times[phase][12], "medianBytes", bytes[phase][6]));
                }
                report.put(material, metrics);
            }
            recording.stop(); recording.dump(directory.resolve("perf-" + label + ".jfr"));
        } finally { config.setAntiXrayBlock("minecraft:overworld", old); }
        String json = new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(report);
        java.nio.file.Files.writeString(directory.resolve("perf-" + label + ".json"), json);
        System.out.println("[AntiXrayPerformance] " + new com.google.gson.Gson().toJson(report));
        test.succeed();
    }

    private static Arena benchmarkArena(GameTestHelper test) {
        var level = test.getLevel(); var factory = PalettedContainerFactory.create(level.registryAccess());
        ChunkPos first = new ChunkPos(65_536, 65_536);
        // Isolated from all game-test structures: identical solid floor, empty
        // surrounding sky and biome palettes regardless of random test placement.
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 8; dx++) {
            var chunk = level.getChunk(first.x + dx, first.z + dz);
            for (int y = level.getMinY(); y < level.getMaxY(); y += 16) {
                chunk.getSections()[level.getSectionIndex(y)] = y < 64
                        ? new LevelChunkSection(new PalettedContainer<>(Blocks.STONE.defaultBlockState(), factory.blockStatesStrategy()), factory.createForBiomes())
                        : new LevelChunkSection(factory);
            }
            Heightmap.primeHeightmaps(chunk, EnumSet.allOf(Heightmap.Types.class));
        }
        return new Arena(test, 8, true, first);
    }

    private static void exposeNorth(Arena a, int part) {
        var neighbor = a.level.getChunk(a.parts[part].getPos().x, a.parts[part].getPos().z - 1);
        for (int y = 64; y < a.level.getMaxY(); y++) for (int x = 0; x < 16; x++)
            neighbor.getSection(a.level.getSectionIndex(y)).setBlockState(x, y & 15, 15, Blocks.AIR.defaultBlockState(), false);
        Heightmap.primeHeightmaps(neighbor, EnumSet.allOf(Heightmap.Types.class)); SurfaceProfiles.clear();
    }

    private static void step(ClientWorldView view, int nodes) { AntiXrayFeature.discoveryBudget().reset(1_000_000_000L, nodes); view.prepareTick(); view.refresh(Long.MAX_VALUE); }
    private static void drain(ClientWorldView view) {
        for (int i = 0; i < 200; i++) { step(view, 64); if (!view.hasPendingWork()) return; }
        throw new AssertionError("Section graph did not finish");
    }
    private static Observer observer(ServerLevel level, BlockPos pos) {
        var profile = new GameProfile(UUID.randomUUID(), "AntiXrayTest");
        var player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        var connection = new RecordingConnection();
        new ServerGamePacketListenerImpl(level.getServer(), connection, player, CommonListenerCookie.createInitial(profile, false));
        player.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        return new Observer(player, connection);
    }
    private record Observer(ServerPlayer player, RecordingConnection connection) {}
    private static final class RecordingConnection extends Connection {
        final List<Packet<?>> packets = new ArrayList<>();
        RecordingConnection() { super(PacketFlow.SERVERBOUND); }
        @Override public void send(Packet<?> packet, ChannelFutureListener callback, boolean flush) { packets.add(packet); }
    }
    private static final class Arena {
        static final int SUMMIT = 176;
        final ServerLevel level; final PalettedContainerFactory factory; final LevelChunk[] parts;
        final int x, z; final BlockPos eye, chest, pocket;
        Arena(GameTestHelper test, int count, boolean open) {
            this(test, count, open, test.getLevel().getChunkAt(test.absolutePos(BlockPos.ZERO)).getPos());
        }
        Arena(GameTestHelper test, int count, boolean open, ChunkPos first) {
            level = test.getLevel(); factory = PalettedContainerFactory.create(level.registryAccess());
            x = first.getMinBlockX(); z = first.getMinBlockZ();
            parts = new LevelChunk[count];
            for (int i = 0; i < count; i++) {
                LevelChunk chunk = level.getChunk(first.x + i, first.z); parts[i] = chunk;
                for (int y = 64; y < SUMMIT; y += 16) chunk.getSections()[level.getSectionIndex(y)] = filled(Blocks.STONE.defaultBlockState());
                var top = new LevelChunkSection(factory);
                for (int zz = 0; zz < 16; zz++) for (int xx = 0; xx < 16; xx++) top.setBlockState(xx, 0, zz, Blocks.GRASS_BLOCK.defaultBlockState());
                chunk.getSections()[level.getSectionIndex(SUMMIT)] = top;
                for (int y = SUMMIT + 16; y < level.getMaxY(); y += 16) chunk.getSections()[level.getSectionIndex(y)] = new LevelChunkSection(factory);
                if (open || i == 0 || i == count - 1) chunk.getSections()[level.getSectionIndex(80)] = new LevelChunkSection(factory);
                Heightmap.primeHeightmaps(chunk, EnumSet.allOf(Heightmap.Types.class));
            }
            eye = new BlockPos(x + 8, 82, z + 8);
            chest = new BlockPos(parts[count - 1].getPos().getMinBlockX() + 8, 82, z + 8);
            pocket = new BlockPos(x + 13, 93, z + 13);
            if (!open) {
                for (int dx = -2; dx <= 2; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -2; dz <= 2; dz++) level.setBlock(pocket.offset(dx, dy, dz), Blocks.STONE.defaultBlockState(), 2);
                level.setBlock(pocket, Blocks.AIR.defaultBlockState(), 2);
                level.setBlock(chest, Blocks.CHEST.defaultBlockState(), 2);
                level.setBlock(chest.offset(1, 0, 1), Blocks.DIAMOND_ORE.defaultBlockState(), 2);
            }
            SurfaceProfiles.clear(); SectionVisibility.clear();
        }
        LevelChunkSection filled(BlockState state) { return new LevelChunkSection(new PalettedContainer<>(state, factory.blockStatesStrategy()), factory.createForBiomes()); }
        void openMiddle() { for (int y = 82; y <= 83; y++) for (int xx = x + 16; xx < x + 32; xx++) level.setBlock(new BlockPos(xx, y, z + 8), Blocks.AIR.defaultBlockState(), 3); }
    }
    private static ClientboundLevelChunkWithLightPacket packet(Arena a, int part) { return new ClientboundLevelChunkWithLightPacket(a.parts[part], a.level.getLightEngine(), null, null); }
    private static ClientboundLevelChunkWithLightPacket register(Arena a, ClientWorldView view, int part) { return (ClientboundLevelChunkWithLightPacket) view.filter(packet(a, part)); }
    private static void registerAll(Arena a, ClientWorldView view) { for (int i = 0; i < a.parts.length; i++) register(a, view, i); }
    private static ClientboundLevelChunkWithLightPacket lastChunk(Observer observer, ChunkPos pos) {
        ClientboundLevelChunkWithLightPacket last = null;
        for (var packet : observer.connection.packets) if (packet instanceof ClientboundLevelChunkWithLightPacket full && full.getX() == pos.x && full.getZ() == pos.z) last = full;
        return last;
    }
    private static BlockState read(ServerLevel level, ClientboundLevelChunkWithLightPacket packet, BlockPos pos) { return readSection(level, packet, level.getSectionIndex(pos.getY())).getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15); }
    private static LevelChunkSection readSection(ServerLevel level, ClientboundLevelChunkWithLightPacket packet, int index) {
        if (packet == null) throw new AssertionError("No published chunk");
        var buffer = packet.getChunkData().getReadBuffer(); var section = new LevelChunkSection(PalettedContainerFactory.create(level.registryAccess()));
        for (int i = 0; i <= index; i++) section.read(buffer); return section;
    }
    private static boolean hasTag(ClientboundLevelChunkWithLightPacket packet, BlockPos pos) {
        for (Object tag : ((AntiXrayChunkDataAccessor) packet.getChunkData()).dodo$getBlockEntities()) {
            var info = (AntiXrayBlockEntityInfoAccessor) tag;
            if (info.dodo$getY() == pos.getY() && ((info.dodo$getPackedXZ() >> 4) & 15) == (pos.getX() & 15) && (info.dodo$getPackedXZ() & 15) == (pos.getZ() & 15)) return true;
        }
        return false;
    }
    private static ClientboundLightUpdatePacket uniformLight(Arena a, int part, int value) {
        var packet = new ClientboundLightUpdatePacket(a.parts[part].getPos(), a.level.getLightEngine(), new BitSet(), new BitSet()); var data = packet.getLightData();
        for (int s = 0; s < a.level.getSectionsCount() + 2; s++) {
            byte[] raw = new byte[2048]; Arrays.fill(raw, (byte) (value | value << 4));
            data.getBlockYMask().set(s); data.getBlockUpdates().add(raw); data.getSkyYMask().set(s); data.getSkyUpdates().add(raw);
        }
        return packet;
    }
    private static int skyLight(ServerLevel level, ClientboundLightUpdatePacketData data, BlockPos pos) {
        int section = level.getSectionIndex(pos.getY()) + 1; if (!data.getSkyYMask().get(section)) return 0;
        byte[] raw = data.getSkyUpdates().get(data.getSkyYMask().get(0, section).cardinality());
        int cell = ((pos.getY() & 15) << 8) | ((pos.getZ() & 15) << 4) | (pos.getX() & 15);
        return ((raw[cell >> 1] & 255) >> ((cell & 1) * 4)) & 15;
    }
    private static int light(ServerLevel level, ClientboundLightUpdatePacketData data, BlockPos pos) {
        int section = level.getSectionIndex(pos.getY()) + 1; if (!data.getBlockYMask().get(section)) return 0;
        byte[] raw = data.getBlockUpdates().get(data.getBlockYMask().get(0, section).cardinality());
        int cell = ((pos.getY() & 15) << 8) | ((pos.getZ() & 15) << 4) | (pos.getX() & 15); return ((raw[cell >> 1] & 255) >> ((cell & 1) * 4)) & 15;
    }
}

package dodo.dodosmpplugin.feature;

import com.mojang.authlib.GameProfile;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.stasis.StasisData;
import io.netty.channel.ChannelFutureListener;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

public final class FishingStasisTests {
    @GameTest
    public void detachedLineDisappearsForExistingAndFutureObservers(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(FishingStasisFeature.ID);
        config.setEnabled(FishingStasisFeature.ID, true);
        var owner = player(test, "LineOwner");
        var observer = player(test, "LineObserver");
        BlockPos plate = test.absolutePos(new BlockPos(2, 2, 2));
        var level = test.getLevel();
        level.setBlockAndUpdate(plate.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(plate, Blocks.HEAVY_WEIGHTED_PRESSURE_PLATE.defaultBlockState());
        FishingHook hook = cast(owner, new ItemStack(Items.FISHING_ROD), plate);
        FishingHook current = null;
        try {
            test.assertTrue(hook.broadcastToPlayer(observer), "Ordinary cast remains visible with its normal line");
            trackFor(hook, owner);
            trackFor(hook, observer);
            FishingStasisFeature.detach(hook, owner);
            int id = hook.getId();
            test.assertTrue(sawRemoval(owner, id), "Owner receives immediate client removal when hook detaches");
            test.assertTrue(sawRemoval(observer, id), "Nearby observer receives immediate client removal too");
            test.assertFalse(hook.broadcastToPlayer(observer), "Detached hook cannot reappear when tracking refreshes");
            test.assertFalse(hook.broadcastToPlayer(player(test, "NewObserver")), "New arrivals never receive a detached fishing line");
            var marker = FishingStasisFeature.markerFor(hook);
            test.assertTrue(marker != null && !marker.isRemoved() && marker.getType() == EntityType.TEXT_DISPLAY,
                    "Detached bobber has a visible vanilla marker with no fishing-line renderer");
            test.assertTrue(marker.broadcastToPlayer(observer), "Marker stays visible even when original hook is hidden");
            test.assertTrue(marker.isIgnoringBlockTriggers(), "Visual marker cannot add pressure-plate weight");
            test.assertFalse(marker.shouldBeSaved(), "Runtime marker is not persisted as an orphan entity");
            hook.tick();
            test.assertFalse(hook.isRemoved(), "Client removal preserves the real server bobber");
            test.assertTrue(level.getBlockState(plate).getValue(BlockStateProperties.POWER) > 0,
                    "Hidden bobber still holds its pressure plate down");
            current = cast(owner, new ItemStack(Items.FISHING_ROD), plate);
            test.assertTrue(current.broadcastToPlayer(observer) && owner.fishing == current,
                    "A new rod has a normal visible cast while old stasis hook stays hidden");
            hook.setPos(hook.position().add(0.25, 0, 0));
            hook.tick();
            test.assertTrue(marker.position().equals(hook.position()), "Marker follows server bobber motion");
            FishingStasisFeature.detach(hook, owner);
            test.assertTrue(FishingStasisFeature.markerFor(hook) == marker, "Repeated detach does not duplicate the marker");
            test.assertTrue(owner.fishing == current, "Updating old marker preserves new active cast");
            hook.discard();
            test.assertTrue(marker.isRemoved() && FishingStasisFeature.markerFor(hook) == null,
                    "Removing real hook also removes its marker");
            test.succeed();
        } finally {
            hook.discard();
            if (current != null) current.discard();
            config.setEnabled(FishingStasisFeature.ID, enabled);
        }
    }

    private static boolean sawRemoval(PacketPlayer player, int id) {
        return player.packets.stream().anyMatch(packet -> packet instanceof
                net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket removed
                && removed.getEntityIds().contains(id));
    }

    private static void trackFor(FishingHook hook, ServerPlayer player) throws Exception {
        var map = ((net.minecraft.server.level.ServerLevel) hook.level()).getChunkSource().chunkMap;
        var field = net.minecraft.server.level.ChunkMap.class.getDeclaredField("entityMap");
        field.setAccessible(true);
        var tracked = ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) field.get(map)).get(hook.getId());
        var seen = tracked.getClass().getDeclaredField("seenBy");
        seen.setAccessible(true);
        @SuppressWarnings("unchecked")
        var viewers = (Set<net.minecraft.server.network.ServerPlayerConnection>) seen.get(tracked);
        viewers.add(player.connection);
    }

    @GameTest(maxTicks = 160)
    public void boundRodsPersistenceGatewayAndRejoin(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(FishingStasisFeature.ID);
        config.setEnabled(FishingStasisFeature.ID, true);
        var level = test.getLevel();
        var owner = player(test, "StasisOwner");
        var friend = player(test, "StasisFriend");
        var hooks = new ArrayList<FishingHook>();
        var targets = new ArrayList<Entity>();
        try {
            BlockPos iron = test.absolutePos(new BlockPos(2, 2, 2));
            BlockPos gold = test.absolutePos(new BlockPos(4, 2, 2));
            level.setBlockAndUpdate(iron.below(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(gold.below(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(iron, Blocks.HEAVY_WEIGHTED_PRESSURE_PLATE.defaultBlockState());
            level.setBlockAndUpdate(gold, Blocks.LIGHT_WEIGHTED_PRESSURE_PLATE.defaultBlockState());

            ItemStack firstRod = new ItemStack(Items.FISHING_ROD);
            FishingHook first = cast(owner, firstRod, iron);
            hooks.add(first);
            test.assertTrue(FishingStasisFeature.binding(firstRod).equals(first.getUUID()), "Actual cast binds the rod to its hook");
            owner.teleportTo(level, owner.getX() + 33, owner.getY(), owner.getZ(), Set.of(), 0, 0, false);
            test.assertTrue(first.isRemoved() && owner.fishing == null, "Ordinary same-dimension long teleport removes the hook");
            owner.setPos(Vec3.atCenterOf(iron));
            first = cast(owner, firstRod, iron);
            hooks.add(first);
            owner.setPos(owner.position().add(33, 0, 0));
            first.tick();
            test.assertTrue(first.isRemoved(), "Simply moving more than 32 blocks removes the hook");

            var nether = level.getServer().getLevel(Level.NETHER);
            owner.setPos(Vec3.atCenterOf(iron));
            first = cast(owner, firstRod, iron);
            hooks.add(first);
            owner.teleport(new TeleportTransition(nether, owner.position(), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            test.assertTrue(FishingStasisFeature.detached(first) && owner.fishing == null, "Dimension change preserves free bobber");

            owner.teleport(new TeleportTransition(level, Vec3.atCenterOf(gold), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            ItemStack secondRod = new ItemStack(Items.FISHING_ROD);
            FishingHook second = cast(owner, secondRod, gold);
            hooks.add(second);
            owner.teleport(new TeleportTransition(nether, owner.position(), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            test.assertTrue(FishingStasisFeature.detached(second), "Dimension change detaches immediately even at identical coordinates");
            test.assertTrue(!first.isRemoved() && !second.isRemoved(), "One player can own multiple persistent hooks");
            for (int tick = 0; tick < 1250; tick++) { first.tick(); second.tick(); }
            test.assertTrue(!first.isRemoved() && !second.isRemoved(), "Loaded hooks outlive vanilla's 1200-tick ground timeout");
            test.assertTrue(FishingStasisFeature.onGoldPlate(second), "Gold plate is detected from the hook collision box");
            test.assertFalse(FishingStasisFeature.onGoldPlate(first), "Iron plate has normal reconnect behavior");
            test.assertTrue(level.getBlockState(iron).getValue(BlockStateProperties.POWER) > 0, "Detached hook actually holds iron plate down");
            test.assertTrue(level.getBlockState(gold).getValue(BlockStateProperties.POWER) == 1,
                    "Detached hook holds gold plate down without extra weight from visual marker");

            // Genuine entity save/load, not just an index round-trip; no duplicate or new rod binding.
            var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
            test.assertTrue(first.save(output), "Detached vanilla fishing bobber can be serialized");
            UUID firstId = first.getUUID();
            var firstMarker = FishingStasisFeature.markerFor(first);
            first.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
            test.assertTrue(FishingStasisFeature.data(level.getServer()).get(firstId) != null, "Chunk unload preserves index");
            test.assertTrue(firstMarker != null && firstMarker.isRemoved(), "Chunk unload removes runtime marker");
            first = (FishingHook) EntityType.loadEntityRecursive(output.buildResult(), level, EntitySpawnReason.LOAD, entity -> entity);
            test.assertTrue(first != null && first.getUUID().equals(firstId) && FishingStasisFeature.detached(first), "Chunk NBT restores the same persistent hook");
            test.assertFalse(first.broadcastToPlayer(friend), "Reloaded detached bobber stays hidden without respawning its line");
            hooks.add(first);
            level.addFreshEntity(first);
            first.tick();
            test.assertFalse(first.isRemoved(), "Restored hook ticks across dimensions without owner resolution");
            var restoredMarker = FishingStasisFeature.markerFor(first);
            test.assertTrue(restoredMarker != null && !restoredMarker.isRemoved() && restoredMarker != firstMarker,
                    "Loading hook recreates exactly one fresh line-free marker");
            var store = FishingStasisFeature.data(level.getServer());
            var savedIndex = StasisData.TYPE.codec().encodeStart(NbtOps.INSTANCE, store).getOrThrow();
            var restoredIndex = StasisData.TYPE.codec().parse(NbtOps.INSTANCE, savedIndex).getOrThrow();
            test.assertTrue(restoredIndex.get(firstId).owner().equals(owner.getUUID()), "World index persists ownership across restarts");

            // Friend uses the exact transferred item while keeping their own active cast.
            var friendRod = new ItemStack(Items.FISHING_ROD);
            var friendHook = cast(friend, friendRod, test.absolutePos(new BlockPos(6, 2, 2)));
            hooks.add(friendHook);
            friend.setItemInHand(InteractionHand.OFF_HAND, firstRod);
            Items.FISHING_ROD.use(level, friend, InteractionHand.OFF_HAND);
            test.assertTrue(first.isRemoved(), "Transferred rod reels only its own remote hook");
            test.assertFalse(second.isRemoved(), "Another rod's persistent hook is untouched");
            test.assertTrue(friend.fishing == friendHook && !friendHook.isRemoved(), "Removing someone else's old hook preserves current cast");

            // Rejoining removes ordinary hooks and keeps gold; normal reel still releases gold.
            FishingHook ordinary = cast(friend, new ItemStack(Items.FISHING_ROD), iron);
            hooks.add(ordinary);
            FishingStasisFeature.detach(ordinary, friend);
            var ordinaryNbt = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
            ordinary.save(ordinaryNbt);
            UUID ordinaryId = ordinary.getUUID();
            ordinary.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
            var goldNbt = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
            second.save(goldNbt);
            UUID goldId = second.getUUID();
            second.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
            FishingStasisFeature.onJoin(friend);
            FishingStasisFeature.onJoin(owner);
            test.assertTrue(store.get(ordinaryId).release() == StasisData.REJOIN, "Reconnect queues release in unloaded chunk");
            test.assertTrue(store.get(goldId).release() == StasisData.REJOIN, "Gold plate is checked against actual blocks on load");
            ordinary = (FishingHook) EntityType.loadEntityRecursive(ordinaryNbt.buildResult(), level, EntitySpawnReason.LOAD, entity -> entity);
            second = (FishingHook) EntityType.loadEntityRecursive(goldNbt.buildResult(), level, EntitySpawnReason.LOAD, entity -> entity);
            hooks.add(ordinary);
            hooks.add(second);
            level.addFreshEntity(ordinary);
            level.addFreshEntity(second);
            ordinary.tick();
            second.tick();
            test.assertTrue(ordinary.isRemoved(), "Reconnect releases normal plate hook when saved chunk entities load");
            test.assertFalse(second.isRemoved(), "Reconnect keeps gold-plate hooks");
            friend.setItemInHand(InteractionHand.OFF_HAND, secondRod);
            Items.FISHING_ROD.use(level, friend, InteractionHand.OFF_HAND);
            test.assertTrue(second.isRemoved(), "Gold exception does not block explicit use by another player");

            // Short travel and feature disable retain normal rod lifetime rules.
            friend.setPos(Vec3.atCenterOf(iron));
            var nearby = cast(friend, new ItemStack(Items.FISHING_ROD), iron);
            hooks.add(nearby);
            friend.setPos(friend.position().add(10, 0, 0));
            FishingStasisFeature.checkDeparture(friend);
            test.assertFalse(FishingStasisFeature.detached(nearby), "Short travel does not detach");
            friend.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            friend.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            nearby.tick();
            test.assertTrue(nearby.isRemoved(), "Nearby hook still disappears when no rod is held");
            var vanillaRod = new ItemStack(Items.FISHING_ROD);
            var current = cast(friend, vanillaRod, iron);
            hooks.add(current);
            Items.FISHING_ROD.use(level, friend, InteractionHand.MAIN_HAND);
            test.assertTrue(current.isRemoved() && friend.fishing == null, "Current cast still reels through normal vanilla behavior");

            var entityHook = cast(friend, new ItemStack(Items.FISHING_ROD), iron);
            hooks.add(entityHook);
            targets.add(hookEntity(entityHook));
            friend.teleport(new TeleportTransition(nether, friend.position(), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            test.assertTrue(entityHook.isRemoved() && !FishingStasisFeature.detached(entityHook), "Entity-hooked bobber disappears on dimension change");
            test.assertTrue(store.get(entityHook.getUUID()) == null, "Entity hooks are never indexed as persistent");

            // Use an actual configured End Gateway destination (same dimension, distant island).
            var end = level.getServer().getLevel(Level.END);
            var gateway = new BlockPos(1000, 100, 1000);
            end.setBlockAndUpdate(gateway, Blocks.END_GATEWAY.defaultBlockState());
            var gatewayEntity = (net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity) end.getBlockEntity(gateway);
            gatewayEntity.setExitPosition(gateway.offset(1000, 0, 0), true);
            owner.teleport(new TeleportTransition(end, Vec3.atCenterOf(gateway), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            var gatewayHook = cast(owner, new ItemStack(Items.FISHING_ROD), gateway.offset(0, -2, 2));
            hooks.add(gatewayHook);
            var destination = ((net.minecraft.world.level.block.EndGatewayBlock) Blocks.END_GATEWAY).getPortalDestination(end, owner, gateway);
            test.assertTrue(destination != null, "Actual End Gateway supplies a destination");
            useGateway(owner, gateway);
            test.assertTrue(FishingStasisFeature.detached(gatewayHook) && !gatewayHook.isRemoved(), "End Gateway keeps distant island hook immediately, without client timing");
            owner.teleport(new TeleportTransition(end, Vec3.atCenterOf(gateway), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            var gatewayEntityHook = cast(owner, new ItemStack(Items.FISHING_ROD), gateway.offset(0, -2, 2));
            hooks.add(gatewayEntityHook);
            targets.add(hookEntity(gatewayEntityHook));
            useGateway(owner, gateway);
            test.assertTrue(gatewayEntityHook.isRemoved() && !FishingStasisFeature.detached(gatewayEntityHook), "Entity-hooked bobber disappears on actual End Gateway traversal");
            test.assertFalse(gatewayHook.isRemoved(), "A different rod's persistent free hook is unaffected");
            config.setEnabled(FishingStasisFeature.ID, false);
            gatewayHook.tick();
            test.assertTrue(gatewayHook.isRemoved(), "Disabling the module removes loaded persistent hooks");

            // Scheduled plate ticks must observe actual entity removal, activating stasis circuitry.
            test.runAfterDelay(25, () -> {
                test.assertTrue(level.getBlockState(iron).getValue(BlockStateProperties.POWER) == 0, "Iron plate releases after recall");
                test.assertTrue(level.getBlockState(gold).getValue(BlockStateProperties.POWER) == 0, "Gold plate releases after explicit reel");
                test.succeed();
            });
        } finally {
            hooks.forEach(hook -> { if (!hook.isRemoved()) hook.discard(); });
            targets.forEach(Entity::discard);
            config.setEnabled(FishingStasisFeature.ID, enabled);
        }
    }

    private static Entity hookEntity(FishingHook hook) throws Exception {
        var level = (net.minecraft.server.level.ServerLevel) hook.level();
        // These synthetic players do not stream chunks; wait for normal entity visibility.
        var loading = level.getChunkSource().addTicketAndLoadWithRadius(
                net.minecraft.server.level.TicketType.PORTAL, hook.chunkPosition(), 2);
        level.getServer().managedBlock(loading::isDone);
        loading.join();
        var entity = EntityType.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND);
        entity.setPos(hook.position());
        level.addFreshEntity(entity);
        var method = FishingHook.class.getDeclaredMethod("onHitEntity", net.minecraft.world.phys.EntityHitResult.class);
        method.setAccessible(true);
        method.invoke(hook, new net.minecraft.world.phys.EntityHitResult(entity));
        if (hook.getHookedIn() != entity) throw new IllegalStateException("Expected actual entity attachment");
        return entity;
    }

    private static void useGateway(ServerPlayer player, BlockPos gateway) throws Exception {
        player.setPortalCooldown(0);
        player.setAsInsidePortal((net.minecraft.world.level.block.Portal) Blocks.END_GATEWAY, gateway);
        var method = Entity.class.getDeclaredMethod("handlePortal");
        method.setAccessible(true);
        method.invoke(player);
    }

    private static FishingHook cast(ServerPlayer player, ItemStack rod, BlockPos position) {
        player.setItemInHand(InteractionHand.MAIN_HAND, rod);
        Items.FISHING_ROD.use(player.level(), player, InteractionHand.MAIN_HAND);
        FishingHook hook = player.fishing;
        if (hook == null) throw new IllegalStateException("Expected new cast");
        hook.setPos(position.getX() + 0.5, position.getY() + 0.0625, position.getZ() + 0.5);
        hook.setDeltaMovement(Vec3.ZERO);
        hook.setOnGround(true);
        return hook;
    }

    private static final class PacketPlayer extends ServerPlayer {
        final ArrayList<Packet<?>> packets = new ArrayList<>();
        PacketPlayer(net.minecraft.server.level.ServerLevel level, GameProfile profile) {
            super(level.getServer(), level, profile, ClientInformation.createDefault());
        }
    }

    private static PacketPlayer player(GameTestHelper test, String name) {
        var level = test.getLevel();
        var profile = new GameProfile(UUID.randomUUID(), name);
        var player = new PacketPlayer(level, profile);
        var connection = new Connection(PacketFlow.SERVERBOUND) {
            @Override public boolean isConnected() { return true; }
            @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) { player.packets.add(packet); }
        };
        new ServerGamePacketListenerImpl(level.getServer(), connection, player, CommonListenerCookie.createInitial(profile, false));
        player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        player.setPos(Vec3.atCenterOf(test.absolutePos(new BlockPos(2, 3, 2))));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }
}

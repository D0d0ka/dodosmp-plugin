package dodo.dodosmpplugin.anticheat;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.authlib.GameProfile;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.feature.ScytheFeature;
import dodo.dodosmpplugin.feature.AntiXrayFeature;
import io.netty.channel.ChannelFutureListener;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerAbilitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerAbilitiesPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.AttackRange;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class AntiCheatTests {
    @GameTest
    public void budgetAllowsBurstsButStopsSustainedFloods(GameTestHelper test) {
        var budget = new ActionBudget(8, 16, 0);
        for (int i = 0; i < 8; i++) test.assertTrue(budget.take(1, 0), "Initial burst");
        test.assertFalse(budget.take(1, 0), "Excess burst rejected");
        test.assertTrue(budget.take(1, 62_500_000), "One token refills at 16/sec");
        test.assertFalse(budget.take(1, 62_500_000), "No double credit");
        test.assertFalse(budget.take(Double.NaN, 62_500_000), "Invalid costs rejected");
        test.assertFalse(budget.take(1, 1), "Clock reversal cannot refill");
        test.assertTrue(budget.take(8, 10_000_000_000L), "Lag pause restores bounded burst");
        test.assertFalse(budget.take(1, 10_000_000_000L), "Idle time never banks unlimited actions");
        test.succeed();
    }

    @GameTest
    public void miningPreservesCurrentToolAndAttributeSwaps(GameTestHelper test) {
        var mining = new MiningProgress();
        var stone = Blocks.STONE.defaultBlockState();
        mining.start(BlockPos.ZERO, stone);
        for (int i = 0; i < 4; i++) mining.tick(stone);
        test.assertFalse(mining.ready(BlockPos.ZERO, stone, .01f), "Slow current attributes");
        test.assertTrue(mining.ready(BlockPos.ZERO, stone, .25f), "Swap keeps vanilla current-speed calculation");
        test.assertFalse(mining.ready(BlockPos.ZERO, stone, .01f), "Swapping back uses current slow attributes");
        test.assertFalse(mining.ready(BlockPos.ZERO.above(), stone, 1), "Cannot transfer progress to another block");
        mining.tick(Blocks.OBSIDIAN.defaultBlockState());
        test.assertFalse(mining.ready(BlockPos.ZERO, stone, 1), "Replacement invalidates progress");
        mining.start(BlockPos.ZERO, stone);
        test.assertTrue(mining.ready(BlockPos.ZERO, stone, 1), "Legitimate instant mining allowed");
        test.assertTrue(mining.ready(BlockPos.ZERO, stone, Float.POSITIVE_INFINITY), "Zero-hardness instant mining allowed");
        test.assertFalse(mining.ready(BlockPos.ZERO, stone, Float.NaN), "Invalid speed cannot complete mining");
        test.succeed();
    }

    @GameTest
    public void earlyStopWaitsForServerMiningTime(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
        f.action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK);
        float speed = f.level().getBlockState(f.target).getDestroyProgress(f.player, f.level(), f.target);
        int ticks = (int) Math.ceil(1 / speed);
        for (int i = 1; i < (int) (ticks * .75); i++) f.player.gameMode.tick();
        f.action(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK);
        test.assertTrue(f.level().getBlockState(f.target).is(Blocks.STONE), "Early STOP must not break at vanilla 70% threshold");
        test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundBlockUpdatePacket),
                "Predicted early break is corrected");
        for (int i = 0; i <= ticks; i++) f.player.gameMode.tick();
        test.assertTrue(f.level().getBlockState(f.target).isAir(), "Valid delayed mining eventually completes");
        test.succeed();
    }

    @GameTest
    public void actualToolAndMiningAttributeSwapStillWorks(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
        f.action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK);
        for (int i = 0; i < 10; i++) f.player.gameMode.tick();
        f.player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_PICKAXE));
        f.player.getAttribute(Attributes.BLOCK_BREAK_SPEED).setBaseValue(2);
        f.action(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK);
        test.assertTrue(f.level().getBlockState(f.target).isAir(), "Late tool and mining-attribute swap retains vanilla benefit");
        test.assertTrue(f.player.getAttributeValue(Attributes.BLOCK_BREAK_SPEED) == 2,
                "Anti-cheat must not change swapped mining attributes");
        test.succeed();
    }

    @GameTest
    public void abortAndNewBlockDoNotKeepOldProgress(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
        f.action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK);
        for (int i = 0; i < 115; i++) f.player.gameMode.tick();
        f.action(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK);
        f.action(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK);
        for (int i = 0; i < 160; i++) f.player.gameMode.tick();
        test.assertTrue(f.level().getBlockState(f.target).is(Blocks.STONE), "Aborted delayed break stays cancelled");
        f.action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK);
        test.assertFalse(f.player.gameMode.destroyBlock(f.target), "Restarted mining gets no old time credit");
        test.succeed();
    }

    @GameTest
    public void instantMiningAndCreativeRemainUsable(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.target, Blocks.TORCH.defaultBlockState(), 3);
        f.action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK);
        test.assertTrue(f.level().getBlockState(f.target).isAir(), "Normal instant-break blocks work");
        f.player.setGameMode(GameType.CREATIVE);
        f.level().setBlock(f.target, Blocks.OBSIDIAN.defaultBlockState(), 3);
        f.action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK);
        test.assertTrue(f.level().getBlockState(f.target).isAir(), "Creative instant mining is exempt");
        test.succeed();
    }

    @GameTest
    public void fastPlaceAndInvalidHitAreRejected(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
        ItemStack stack = new ItemStack(Items.COBBLESTONE, 64);
        var hit = new BlockHitResult(Vec3.atCenterOf(f.target).add(-.5, 0, 0), Direction.WEST, f.target, false);
        test.assertTrue(AntiCheat.useBlock(f.player, hit), "Normal block interaction accepted");
        var invalid = new BlockHitResult(Vec3.atCenterOf(f.target).add(20, 0, 0), Direction.WEST, f.target, false);
        f.player.setItemSlot(EquipmentSlot.MAINHAND, stack);
        InteractionResult result = f.player.gameMode.useItemOn(f.player, f.level(), stack, InteractionHand.MAIN_HAND, invalid);
        test.assertTrue(result == InteractionResult.FAIL, "Forged hit rejected before placement");
        test.assertTrue(stack.getCount() == 64, "Rejected placement consumes no items");
        test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundBlockUpdatePacket),
                "Rejected placement corrects client blocks");
        test.succeed();
    }

    @GameTest
    public void blockReachAndWallsUseServerGeometry(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
        test.assertTrue(AntiCheat.blockReach(f.player, f.target), "Visible nearby block");
        test.assertFalse(AntiCheat.blockReach(f.player, f.target.offset(20, 0, 0)), "Remote block rejected");
        f.player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE).setBaseValue(30);
        f.level().setBlock(f.target, Blocks.AIR.defaultBlockState(), 3);
        test.assertTrue(AntiCheat.blockReach(f.player, f.base.offset(8, 1, 0)), "Server-granted block range preserved");
        f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
        for (int y = 0; y <= 3; y++) for (int z = -1; z <= 1; z++) {
            f.level().setBlock(f.base.offset(1, y, z), Blocks.STONE.defaultBlockState(), 3);
        }
        test.assertFalse(AntiCheat.blockReach(f.player, f.target), "Solid wall prevents remote mining/placement");
        test.succeed();
    }

    @GameTest
    public void combatPreservesScytheAndSwappedRanges(GameTestHelper test) {
        Fixture f = new Fixture(test);
        ArmorStand target = new ArmorStand(f.level(), f.player.getX() + 4.2, f.player.getY(), f.player.getZ());
        test.assertFalse(AntiCheat.attack(f.player, target), "Unarmed extended reach rejected");
        ItemStack hoe = new ItemStack(Items.IRON_HOE);
        ScytheFeature.updateRange(hoe);
        f.player.setItemSlot(EquipmentSlot.MAINHAND, hoe);
        test.assertTrue(AntiCheat.attack(f.player, target), "Scythe retains longer reach");
        AttackRange custom = new AttackRange(0, 9, 0, 9, .1f, 1);
        ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.set(DataComponents.ATTACK_RANGE, custom);
        f.player.setItemSlot(EquipmentSlot.MAINHAND, sword);
        target.setPos(f.player.getX() + 8, f.player.getY(), f.player.getZ());
        test.assertTrue(AntiCheat.attack(f.player, target), "Swapped custom component range preserved");
        f.player.getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(100);
        f.player.getAttribute(Attributes.ATTACK_SPEED).setBaseValue(100);
        for (int i = 0; i < 30; i++) {
            test.assertTrue(AntiCheat.attack(f.player, target), "Legitimate high attack-speed attribute allowed");
        }
        test.assertTrue(f.player.getAttributeValue(Attributes.ATTACK_DAMAGE) == 100,
                "Anti-cheat leaves attack damage untouched");
        test.assertTrue(custom.equals(sword.get(DataComponents.ATTACK_RANGE)), "Custom range is never overwritten");
        test.succeed();
    }

    @GameTest
    public void groundClaimsAndMovementAttributes(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.base.below(), Blocks.STONE.defaultBlockState(), 3);
        var grounded = new ServerboundMovePlayerPacket.Pos(f.player.position(), true, false);
        test.assertTrue(AntiCheat.ground(f.player, grounded), "Real ground contact allowed");
        f.player.setPos(f.player.getX(), f.player.getY() + 5, f.player.getZ());
        var airborne = new ServerboundMovePlayerPacket.Pos(f.player.position(), true, false);
        test.assertFalse(AntiCheat.ground(f.player, airborne), "NoFall ground spoof rejected in open air");
        f.player.tickCount += 100;
        AntiCheat.move(f.player, new ServerboundMovePlayerPacket.Pos(f.player.position(), false, false));
        f.player.tickCount += 100;
        var fast = new ServerboundMovePlayerPacket.Pos(f.player.position().add(5, 0, 0), false, false);
        test.assertFalse(AntiCheat.move(f.player, fast), "Blatant horizontal speed rejected");
        f.player.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(2);
        f.player.tickCount++;
        test.assertTrue(AntiCheat.move(f.player, fast), "Swapped movement-speed attribute respected");
        f.player.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(.1);
        f.player.setDeltaMovement(new Vec3(4, 1, 0));
        test.assertTrue(AntiCheat.move(f.player, fast), "Server-applied knockback without damage remains allowed");
        f.player.getAbilities().mayfly = true;
        test.assertTrue(AntiCheat.move(f.player, new ServerboundMovePlayerPacket.Pos(f.player.position().add(40, 0, 0), false, false)),
                "Server-granted flight remains exempt");
        test.succeed();
    }

    @GameTest
    public void togglesAndMonitorModeApplyImmediately(GameTestHelper test) {
        Fixture f = new Fixture(test);
        var config = DodoConfig.getInstance();
        try {
            BlockPos far = f.target.offset(20, 0, 0);
            config.setSetting("anticheat_log_only", true);
            test.assertTrue(AntiCheat.blockReach(f.player, far), "Monitor mode permits flagged actions");
            config.setSetting("anticheat_log_only", false);
            test.assertFalse(AntiCheat.blockReach(f.player, far), "Enforcement resumes immediately");
            config.setSetting("anticheat_disable_reach", true);
            test.assertTrue(AntiCheat.blockReach(f.player, far), "Individual check can be disabled");
            config.setSetting("anticheat_disable_reach", false);
            config.setEnabled("anticheat", false);
            test.assertTrue(AntiCheat.blockReach(f.player, far), "Entire feature can be disabled");
        } finally {
            config.setEnabled("anticheat", true);
            config.setSetting("anticheat_disable_reach", false);
            config.setSetting("anticheat_log_only", false);
        }
        test.succeed();
    }

    @GameTest
    public void actualMovementPacketsCannotResetFallDistanceInAir(GameTestHelper test) {
        Fixture f = new Fixture(test);
        // Actual movement updates vanilla's chunk tracking, so this observer must
        // also be registered with the world (packet-only observers need not be).
        f.level().addNewPlayer(f.player);
        try {
            f.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            f.level().setBlock(f.base.below(), Blocks.STONE.defaultBlockState(), 3);
            f.player.setPos(f.player.getX(), f.player.getY() + 6, f.player.getZ());
            f.player.fallDistance = 5;
            f.player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(
                    f.player.position().add(0, -1, 0), true, false));
            test.assertFalse(f.player.onGround(), "Packet mixin discards unsupported ground flag");
            test.assertTrue(f.player.fallDistance >= 5, "Falling distance is retained for vanilla landing damage");
            float health = f.player.getHealth();
            f.player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(
                    f.base.getX() + .5, f.base.getY(), f.base.getZ() + .5, true, false));
            test.assertTrue(f.player.getHealth() < health, "NoFall spoof still results in actual vanilla landing damage");
        } finally {
            f.level().removePlayerImmediately(f.player, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
        }
        test.succeed();
    }

    @GameTest
    public void packetFloodKeepsPredictionAcknowledgementsAndInventoryConsistent(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().addNewPlayer(f.player);
        try {
            f.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
            // A real loaded client is required: on a slow test runner the packet
            // budget can refill before the last request reaches normal handling.
            // Keep the destination occupied so both valid handling and flood
            // rejection must preserve items and acknowledge the prediction.
            f.level().setBlock(f.target.west(), Blocks.BEDROCK.defaultBlockState(), 3);
            ItemStack stack = new ItemStack(Items.COBBLESTONE, 64);
            f.player.setItemSlot(EquipmentSlot.MAINHAND, stack);
            for (int i = 0; i < 80; i++) AntiCheat.rate(f.player, AntiCheat.Rate.PACKET, "packets");
            var hit = new BlockHitResult(Vec3.atCenterOf(f.target).add(-.5, 0, 0), Direction.WEST, f.target, false);
            f.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, hit, 17));
            f.player.connection.tick();
            test.assertTrue(stack.getCount() == 64, "Rejected action cannot consume an item");
            test.assertTrue(f.level().getBlockState(f.target.west()).is(Blocks.BEDROCK), "Rejected action cannot mutate the destination");
            test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundBlockChangedAckPacket ack
                    && ack.sequence() == 17), "Rejected action still acknowledges client prediction");
        } finally {
            f.level().removePlayerImmediately(f.player, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            AntiCheat.remove(f.player);
        }
        test.succeed();
    }

    @GameTest
    public void airborneHoverReturnsToGroundAndCustomGravityIsAllowed(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.base.below(), Blocks.STONE.defaultBlockState(), 3);
        Vec3 ground = f.player.position();
        AntiCheat.movementTick(f.player);
        f.player.setPos(ground.add(0, 5, 0));
        for (int i = 0; i < 130; i++) {
            f.player.tickCount++;
            AntiCheat.movementTick(f.player);
        }
        test.assertTrue(f.player.position().distanceToSqr(ground) < .01, "Sustained unsupported hover is set back");
        test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundPlayerPositionPacket),
                "Setback uses vanilla teleport synchronization");
        f.player.getAttribute(Attributes.GRAVITY).setBaseValue(0);
        f.player.setPos(ground.add(0, 5, 0));
        for (int i = 0; i < 200; i++) {
            f.player.tickCount++;
            AntiCheat.movementTick(f.player);
        }
        test.assertTrue(f.player.getY() == ground.y + 5, "Legitimate swapped zero gravity is preserved");
        test.succeed();
    }

    @GameTest
    public void rotationAndFlightRequestsRespectServerPermissions(GameTestHelper test) {
        Fixture f = new Fixture(test);
        test.assertTrue(PacketChecks.rotation(f.player, new ServerboundMovePlayerPacket.Rot(1440, 90, false, false)),
                "Accumulated yaw and legal pitch are allowed");
        test.assertFalse(PacketChecks.rotation(f.player, new ServerboundMovePlayerPacket.Rot(0, 100, false, false)),
                "Impossible camera pitch rejected");
        test.assertFalse(PacketChecks.rotation(f.player, new ServerboundMovePlayerPacket.Rot(Float.NaN, 0, false, false)),
                "Non-finite rotation rejected");
        test.assertTrue(PacketChecks.abilities(f.player, false), "Stopping flight is always allowed");
        test.assertFalse(PacketChecks.abilities(f.player, true), "Client cannot grant itself flight");
        f.player.getAbilities().mayfly = true;
        test.assertTrue(PacketChecks.abilities(f.player, true), "Server-granted flight is preserved");
        test.assertTrue(f.player.getAbilities().mayfly, "Validation never rewrites server abilities");
        test.succeed();
    }

    @GameTest
    public void verticalChecksPreserveStepJumpAndImpulseSwaps(GameTestHelper test) {
        Fixture f = new Fixture(test);
        var idle = new ServerboundMovePlayerPacket.Pos(f.player.position(), false, false);
        AntiCheat.move(f.player, idle);
        f.player.tickCount += 100;
        AntiCheat.move(f.player, idle);
        f.player.tickCount++;
        var rise = new ServerboundMovePlayerPacket.Pos(f.player.position().add(0, 4, 0), false, false);
        test.assertFalse(AntiCheat.move(f.player, rise), "Four-block single-tick step/high jump is rejected");
        f.player.getAttribute(Attributes.STEP_HEIGHT).setBaseValue(4);
        test.assertTrue(AntiCheat.move(f.player, rise), "Swapped step-height attribute is honored immediately");
        f.player.getAttribute(Attributes.STEP_HEIGHT).setBaseValue(.6);
        f.player.getAttribute(Attributes.JUMP_STRENGTH).setBaseValue(2);
        test.assertTrue(AntiCheat.move(f.player, rise), "Swapped jump-strength attribute is honored immediately");
        f.player.getAttribute(Attributes.JUMP_STRENGTH).setBaseValue(.42);
        f.player.setDeltaMovement(new Vec3(0, 3, 0));
        test.assertTrue(AntiCheat.move(f.player, rise), "Server-applied upward impulse remains allowed");
        test.succeed();
    }

    @GameTest
    public void entityInteractionsCheckGeometryAndCurrentRange(GameTestHelper test) {
        Fixture f = new Fixture(test);
        ArmorStand stand = new ArmorStand(f.level(), f.player.getX() + 2, f.player.getY(), f.player.getZ());
        test.assertTrue(PacketChecks.entityInteraction(f.player, stand, new Vec3(0, 1, 0)), "Normal local hit accepted");
        test.assertFalse(PacketChecks.entityInteraction(f.player, stand, new Vec3(30, 1, 0)), "Forged hit outside entity rejected");
        test.assertFalse(PacketChecks.entityInteraction(f.player, stand, new Vec3(Double.NaN, 1, 0)), "Non-finite entity hit rejected");
        stand.setPos(f.player.position().add(8, 0, 0));
        test.assertFalse(PacketChecks.entityInteraction(f.player, stand, null), "Remote interaction rejected");
        f.player.getAttribute(Attributes.ENTITY_INTERACTION_RANGE).setBaseValue(12);
        test.assertTrue(PacketChecks.entityInteraction(f.player, stand, null), "Swapped entity-interaction range remains usable");
        stand.setPos(f.player.position().add(2, 0, 0));
        wall(f);
        test.assertFalse(PacketChecks.entityInteraction(f.player, stand, null), "Closed wall blocks interaction");
        test.succeed();
    }

    @GameTest
    public void actualEntityPacketCannotEquipThroughWall(GameTestHelper test) {
        Fixture f = new Fixture(test);
        ArmorStand stand = new ArmorStand(f.level(), f.player.getX() + 2, f.player.getY(), f.player.getZ());
        f.level().addFreshEntity(stand);
        f.level().addNewPlayer(f.player);
        try {
            f.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            f.player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_CHESTPLATE));
            var packet = ServerboundInteractPacket.createInteractionPacket(stand, false,
                    InteractionHand.MAIN_HAND, new Vec3(0, 1.2, 0));
            test.assertTrue(PacketChecks.entityPacket(f.player, packet), "Legitimate interactAt dispatch accepted");
            f.player.connection.handleInteract(packet);
            test.assertTrue(stand.getItemBySlot(EquipmentSlot.CHEST).is(Items.DIAMOND_CHESTPLATE),
                    "Visible positive-control packet equips the armor stand");
            stand.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
            f.player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_CHESTPLATE));
            wall(f);
            f.player.connection.handleInteract(packet);
            test.assertTrue(stand.getItemBySlot(EquipmentSlot.CHEST).isEmpty(), "Blocked interaction cannot change target equipment");
            test.assertTrue(f.player.getMainHandItem().is(Items.DIAMOND_CHESTPLATE), "Blocked interaction consumes no held item");
        } finally {
            stand.discard();
            f.level().removePlayerImmediately(f.player, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
        }
        test.succeed();
    }

    @GameTest
    public void inventoryAcceptsVanillaGesturesAndRejectsForgedInputs(GameTestHelper test) {
        Fixture f = new Fixture(test);
        test.assertTrue(PacketChecks.inventory(f.player, click(f, 9, 0, ClickType.PICKUP)), "Normal inventory click");
        test.assertTrue(PacketChecks.inventory(f.player, click(f, 9, 40, ClickType.SWAP)), "Offhand swap preserved");
        for (int button : new int[]{0, 1, 2, 4, 5, 6}) {
            test.assertTrue(PacketChecks.inventory(f.player, click(f, -999, button, ClickType.QUICK_CRAFT)), "Valid drag-craft phase");
        }
        test.assertFalse(PacketChecks.inventory(f.player, click(f, 9, 127, ClickType.SWAP)), "Invalid hotbar button rejected");
        test.assertFalse(PacketChecks.inventory(f.player, click(f, 9, 3, ClickType.QUICK_CRAFT)), "Invalid drag phase rejected");
        test.assertFalse(PacketChecks.inventory(f.player, click(f, 9, 8, ClickType.QUICK_CRAFT)), "Creative-only drag unavailable in survival");
        test.assertFalse(PacketChecks.inventory(f.player, click(f, 32000, 0, ClickType.PICKUP)), "Out-of-menu slot rejected");
        var predictions = new Int2ObjectOpenHashMap<HashedStack>();
        predictions.put(32000, HashedStack.EMPTY);
        var corrupt = new ServerboundContainerClickPacket(f.player.containerMenu.containerId, 0, (short) 9, (byte) 0,
                ClickType.PICKUP, predictions, HashedStack.EMPTY);
        test.assertFalse(PacketChecks.inventory(f.player, corrupt), "Forged prediction slot rejected");
        var stale = new ServerboundContainerClickPacket(f.player.containerMenu.containerId + 1, 0, (short) 9, (byte) 0,
                ClickType.PICKUP, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY);
        test.assertTrue(PacketChecks.inventory(f.player, stale), "Delayed old-menu packets are left to vanilla");
        test.succeed();
    }

    @GameTest
    public void inventoryFloodAndRejectedClickResynchronizeItems(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.player.initInventoryMenu();
        f.player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 12));
        f.connection.packets.clear();
        f.player.connection.handleContainerClick(click(f, 32000, 0, ClickType.PICKUP));
        test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundContainerSetContentPacket),
                "Rejected inventory packet sends authoritative contents");
        test.assertTrue(f.player.getInventory().getItem(0).getCount() == 12, "Rejected packet cannot modify inventory");
        int rejected = 0;
        for (int i = 0; i < 100; i++) if (!PacketChecks.inventory(f.player, click(f, 9, 0, ClickType.QUICK_MOVE))) rejected++;
        test.assertTrue(rejected >= 25, "Sustained inventory automation is bounded while allowing full-chest bursts");
        test.succeed();
    }

    @GameTest
    public void vehicleFloodAndIllegalFlightPacketsAreCorrected(GameTestHelper test) {
        Fixture f = new Fixture(test);
        var vehicle = new Boat(EntityType.OAK_BOAT, f.level(), () -> Items.OAK_BOAT);
        vehicle.setPos(f.player.position());
        test.assertTrue(f.player.startRiding(vehicle), "Test player mounts a boat");
        try {
            f.connection.packets.clear();
            f.player.connection.handleMoveVehicle(new ServerboundMoveVehiclePacket(new Vec3(Double.NaN, 0, 0), 0, 0, false));
            test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundMoveVehiclePacket),
                    "Invalid vehicle input resynchronizes the rider");
            var normal = new ServerboundMoveVehiclePacket(vehicle.position(), 720, 0, false);
            int rejected = 0;
            for (int i = 0; i < 65; i++) if (!PacketChecks.vehicle(f.player, normal)) rejected++;
            test.assertTrue(rejected >= 20, "Vehicle packets cannot bypass timer limit");
        } finally { f.player.stopRiding(); }
        var abilities = new Abilities();
        abilities.flying = true;
        f.player.connection.handlePlayerAbilities(new ServerboundPlayerAbilitiesPacket(abilities));
        test.assertFalse(f.player.getAbilities().flying, "Unauthorized ability packet does not enable flight");
        test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundPlayerAbilitiesPacket),
                "Client receives server-authorized abilities after rejection");
        test.succeed();
    }

    @GameTest
    public void newChecksHonorMonitorModeAndIndividualToggles(GameTestHelper test) {
        Fixture f = new Fixture(test);
        var config = DodoConfig.getInstance();
        try {
            config.setSetting("anticheat_log_only", true);
            test.assertTrue(PacketChecks.abilities(f.player, true), "Monitor mode permits flagged flight requests");
            test.assertTrue(PacketChecks.inventory(f.player, click(f, 32000, 0, ClickType.PICKUP)), "Monitor mode permits flagged inventory input");
            config.setSetting("anticheat_log_only", false);
            config.setSetting("anticheat_disable_rotation", true);
            test.assertTrue(PacketChecks.rotation(f.player, new ServerboundMovePlayerPacket.Rot(0, 100, false, false)),
                    "Rotation check can be disabled independently");
            config.setSetting("anticheat_disable_abilities", true);
            test.assertTrue(PacketChecks.abilities(f.player, true), "Ability check can be disabled independently");
        } finally {
            config.setSetting("anticheat_log_only", false);
            config.setSetting("anticheat_disable_rotation", false);
            config.setSetting("anticheat_disable_abilities", false);
        }
        test.succeed();
    }

    private static ServerboundContainerClickPacket click(Fixture f, int slot, int button, ClickType type) {
        return new ServerboundContainerClickPacket(f.player.containerMenu.containerId, 0, (short) slot, (byte) button,
                type, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY);
    }

    @GameTest
    public void fastBlocksDelayModesCannotExceedVanillaCadence(GameTestHelper test) {
        // The supplied FastBlocks JAR clamps Minecraft's held-use delay to 0..4.
        // Replay its 20 TPS request schedule without relying on test wall-clock speed.
        for (int clientDelay = 0; clientDelay <= 4; clientDelay++) {
            PlacementCadence cadence = new PlacementCadence();
            int accepted = 0;
            for (int tick = 0; tick < 100; tick += Math.max(1, clientDelay)) {
                long now = tick * 50_000_000L;
                if (cadence.ready(now, 200, PlacementCadence.DEFAULT_BURST)) {
                    cadence.placed(now, 200, PlacementCadence.DEFAULT_BURST);
                    accepted++;
                }
            }
            test.assertTrue(accepted <= 25 + PlacementCadence.DEFAULT_BURST - 1,
                    "FastBlocks delay " + clientDelay + " cannot exceed sustained rate plus bounded burst");
            if (clientDelay == 4) test.assertTrue(accepted == 25, "Vanilla held-use cadence remains fully usable");
        }
        PlacementCadence cadence = new PlacementCadence();
        for (int i = 0; i < PlacementCadence.DEFAULT_BURST; i++) cadence.placed(500_000_000L, 200, PlacementCadence.DEFAULT_BURST);
        test.assertFalse(cadence.ready(500_000_000L, 200, PlacementCadence.DEFAULT_BURST), "Burst capacity is bounded");
        test.assertFalse(cadence.ready(685_000_000L, 200, PlacementCadence.DEFAULT_BURST), "Old 185ms fallback cannot refill a full token");
        test.assertTrue(cadence.ready(700_000_000L, 200, PlacementCadence.DEFAULT_BURST), "Normal wall-time cadence remains usable");
        var configured = new PlacementCadence();
        configured.placed(500_000_000L, 300, 1);
        test.assertFalse(configured.ready(700_000_000L, 300, 1), "Configured refill rate is enforced");
        test.succeed();
    }

    @GameTest(maxTicks = 2000)
    public void fastBlocksSurvivalPacketsCannotPlaceConsecutiveBlocks(GameTestHelper test) {
        placementPacketSequence(test, GameType.SURVIVAL);
    }

    @GameTest(maxTicks = 2000)
    public void fastBlocksCreativePacketsCannotBypassPlacementChecks(GameTestHelper test) {
        placementPacketSequence(test, GameType.CREATIVE);
    }

    private static void placementPacketSequence(GameTestHelper test, GameType mode) {
        Fixture f = new Fixture(test);
        f.player.setGameMode(mode);
        f.player.initInventoryMenu();
        f.level().addNewPlayer(f.player);
        try {
            f.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            BlockPos second = f.target.south();
            f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
            f.level().setBlock(second, Blocks.STONE.defaultBlockState(), 3);
            f.level().setBlock(f.target.above(), Blocks.AIR.defaultBlockState(), 3);
            f.level().setBlock(second.above(), Blocks.AIR.defaultBlockState(), 3);
            var chunk = f.level().getChunkAt(second);
            f.player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk, f.level().getLightEngine(), null, null));
            ItemStack main = new ItemStack(Items.COBBLESTONE, 64);
            ItemStack offhand = new ItemStack(Items.OAK_PLANKS, 64);
            f.player.setItemSlot(EquipmentSlot.MAINHAND, main);
            f.player.setItemSlot(EquipmentSlot.OFFHAND, offhand);
            // Seed earlier successful placements so this packet spends the last
            // permitted burst token rather than assuming a strict per-click delay.
            for (int i = 1; i < AntiCheatSettings.number(AntiCheatSettings.PLACE_BURST); i++) AntiCheat.placed(f.player);
            f.player.connection.handleUseItemOn(placePacket(f.target, InteractionHand.MAIN_HAND, 41));
            test.assertTrue(f.level().getBlockState(f.target.above()).is(Blocks.COBBLESTONE), "First real placement is allowed");
            int countAfterFirst = main.getCount();
            f.player.connection.handleUseItemOn(placePacket(second, InteractionHand.MAIN_HAND, 42));
            test.assertTrue(f.level().getBlockState(second.above()).isAir(), "Immediate next packet cannot place a second block");
            test.assertTrue(main.getCount() == countAfterFirst, "Denied placement consumes no items");
            f.player.connection.handleUseItemOn(placePacket(second, InteractionHand.OFF_HAND, 43));
            test.assertTrue(f.level().getBlockState(second.above()).isAir(), "Hand/item swapping cannot reset placement cadence");
            test.assertTrue(offhand.getCount() == 64, "Denied offhand placement consumes no items");
            f.player.tickCount += 400;
            f.player.connection.handleUseItemOn(placePacket(second, InteractionHand.OFF_HAND, 44));
            test.assertTrue(f.level().getBlockState(second.above()).isAir(), "Advancing player ticks cannot bypass the real-time interval");
            f.player.connection.tick();
            test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundBlockChangedAckPacket ack
                    && ack.sequence() == 44), "Predicted placements still receive vanilla acknowledgements");
            long notBefore = System.nanoTime() + AntiCheatSettings.number(AntiCheatSettings.PLACE_INTERVAL) * 1_000_000L + 50_000_000L;
            test.runAfterDelay(1, () -> completePlacementAfterInterval(test, f, second, notBefore));
        } catch (Throwable failure) {
            f.level().removePlayerImmediately(f.player, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            AntiCheat.remove(f.player);
            throw failure;
        }
    }

    private static void completePlacementAfterInterval(GameTestHelper test, Fixture f, BlockPos support, long notBefore) {
        // GameTest can advance simulation ticks faster than real time. Poll the
        // same monotonic clock used by placement protection, without blocking a tick.
        if (System.nanoTime() < notBefore) {
            test.runAfterDelay(1, () -> completePlacementAfterInterval(test, f, support, notBefore));
            return;
        }
        try {
            f.player.connection.handleUseItemOn(placePacket(support, InteractionHand.OFF_HAND, 45));
            test.assertTrue(f.level().getBlockState(support.above()).is(Blocks.OAK_PLANKS),
                    "Placement resumes after the real-time interval");
            test.succeed();
        } finally {
            f.level().removePlayerImmediately(f.player, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            AntiCheat.remove(f.player);
        }
    }

    private static ServerboundUseItemOnPacket placePacket(BlockPos support, InteractionHand hand, int sequence) {
        return new ServerboundUseItemOnPacket(hand, new BlockHitResult(Vec3.atCenterOf(support).add(0, .5, 0),
                Direction.UP, support, false), sequence);
    }

    @GameTest
    public void failedPlacementAndChestUseDoNotSpendPlacementCadence(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.player.initInventoryMenu();
        ItemStack stack = new ItemStack(Items.COBBLESTONE, 64);
        f.player.setItemSlot(EquipmentSlot.MAINHAND, stack);
        f.level().setBlock(f.base.below(), Blocks.STONE.defaultBlockState(), 3);
        f.level().setBlock(f.base, Blocks.BEDROCK.defaultBlockState(), 3);
        var blockedHit = new BlockHitResult(Vec3.atCenterOf(f.base.below()).add(0, .5, 0), Direction.UP, f.base.below(), false);
        var blockItem = (BlockItem) stack.getItem();
        test.assertTrue(blockItem.place(new BlockPlaceContext(f.player, InteractionHand.MAIN_HAND, stack, blockedHit))
                == InteractionResult.FAIL, "Occupied destination rejects placement");
        test.assertTrue(AntiCheat.canPlace(f.player), "A failed placement does not start the cooldown");
        f.level().setBlock(f.base, Blocks.AIR.defaultBlockState(), 3);
        f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
        var validHit = placePacket(f.target, InteractionHand.MAIN_HAND, 1).getHitResult();
        test.assertTrue(f.player.gameMode.useItemOn(f.player, f.level(), stack, InteractionHand.MAIN_HAND, validHit)
                .consumesAction(), "First successful placement works immediately after failed attempt");
        for (int i = 1; i < AntiCheatSettings.number(AntiCheatSettings.PLACE_BURST); i++) AntiCheat.placed(f.player);
        test.assertFalse(AntiCheat.canPlace(f.player), "Exhausted burst starts prevention");
        f.level().setBlock(f.target.above(), Blocks.AIR.defaultBlockState(), 3);
        f.level().setBlock(f.target, Blocks.CHEST.defaultBlockState(), 3);
        try {
            test.assertTrue(f.player.gameMode.useItemOn(f.player, f.level(), stack, InteractionHand.MAIN_HAND, validHit)
                    .consumesAction(), "Holding a block does not prevent opening a chest during placement cooldown");
            test.assertTrue(f.player.containerMenu != f.player.inventoryMenu, "Chest menu opens normally");
        } finally { f.player.closeContainer(); }
        test.succeed();
    }

    @GameTest
    public void fastPlaceToggleAndMonitorModeAlsoWorkInCreative(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.player.setGameMode(GameType.CREATIVE);
        var config = DodoConfig.getInstance();
        try {
            for (int i = 0; i < AntiCheatSettings.number(AntiCheatSettings.PLACE_BURST); i++) AntiCheat.placed(f.player);
            test.assertFalse(AntiCheat.canPlace(f.player), "Creative is protected by default");
            config.setSetting("anticheat_log_only", true);
            test.assertTrue(AntiCheat.canPlace(f.player), "Monitor mode permits fast creative placement");
            config.setSetting("anticheat_log_only", false);
            config.setSetting("anticheat_disable_fastplace", true);
            test.assertTrue(AntiCheat.canPlace(f.player), "FastPlace toggle works in creative");
            config.setSetting("anticheat_disable_fastplace", false);
            AntiCheat.placed(f.player);
            config.setEnabled("anticheat", false);
            test.assertTrue(AntiCheat.canPlace(f.player), "Master feature toggle also disables creative protection");
        } finally {
            config.setEnabled("anticheat", true);
            config.setSetting("anticheat_disable_fastplace", false);
            config.setSetting("anticheat_log_only", false);
            AntiCheat.remove(f.player);
        }
        test.succeed();
    }

    @GameTest
    public void groupedAnticheatSettingsCommandsPersistAndSuggestOnlyTheirKeys(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack();
        var config = DodoConfig.getInstance();
        boolean old = config.getSetting("anticheat_alerts", false);
        boolean autoReload = config.getSetting("auto_reload", false);
        try {
            int result = dispatcher.execute("dodosmpplugin settings set anticheat anticheat_alerts true", source);
            test.assertTrue(result == 1 && config.getSetting("anticheat_alerts", false), "Requested grouped command executes");
            String saved = java.nio.file.Files.readString(net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getConfigDir().resolve("dodosmp.json"));
            test.assertTrue(com.google.gson.JsonParser.parseString(saved).getAsJsonObject().getAsJsonObject("settings")
                    .get("anticheat_alerts").getAsBoolean(), "Grouped command preserves the existing flat JSON setting key");
            var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse(
                    "dodosmpplugin settings set anticheat ", source)).get().getList();
            test.assertTrue(suggestions.stream().anyMatch(s -> s.getText().equals("anticheat_alerts")), "Autocomplete includes anticheat keys");
            test.assertFalse(suggestions.stream().anyMatch(s -> s.getText().equals("auto_reload")), "Autocomplete excludes unrelated settings");
            result = dispatcher.execute("dodosmpplugin settings set anticheat auto_reload true", source);
            test.assertTrue(result == 0 && config.getSetting("auto_reload", false) == autoReload, "Group rejects unrelated setting keys");
            result = dispatcher.execute("dodosmpplugin settings set anticheat anticheat_unknown true", source);
            test.assertTrue(result == 0 && !config.getSettings().containsKey("anticheat_unknown"), "Unknown anticheat key cannot be saved");
            test.assertTrue(dispatcher.execute("dodosmpplugin settings list anticheat", source) == 1, "Grouped settings list is available");
            result = dispatcher.execute("dodosmpplugin settings set anticheat_alerts false", source);
            test.assertTrue(result == 1 && !config.getSetting("anticheat_alerts", false), "Existing scripts keep working through the legacy alias");
            Fixture unprivileged = new Fixture(test);
            boolean denied = false;
            try {
                dispatcher.execute("dodosmpplugin settings set anticheat anticheat_alerts true", unprivileged.player.createCommandSourceStack());
            } catch (CommandSyntaxException expected) { denied = true; }
            test.assertTrue(denied && !config.getSetting("anticheat_alerts", false), "Grouped branch retains admin permissions");
        } finally {
            config.setSetting("anticheat_alerts", old);
            config.save();
        }
        test.succeed();
    }

    private static void wall(Fixture f) {
        for (int y = 0; y <= 3; y++) for (int z = -1; z <= 1; z++) {
            f.level().setBlock(f.base.offset(1, y, z), Blocks.STONE.defaultBlockState(), 3);
        }
    }

    @GameTest
    public void weightedWarningsExpireAndRepeatedPacketDetectionsCoalesce(GameTestHelper test) {
        WarningWindow window = new WarningWindow();
        var first = window.record(ViolationType.FASTPLACE, 2, 0, 1_000_000_000L, 250_000_000L);
        test.assertTrue(first.counted() && first.points() == 2, "FastPlace has its configured weight");
        for (int i = 1; i < 100; i++) {
            var duplicate = window.record(ViolationType.FASTPLACE, 2, i * 1_000_000L, 1_000_000_000L, 250_000_000L);
            test.assertTrue(!duplicate.counted() && duplicate.points() == 2, "Packet bursts cannot multiply one warning");
        }
        var reach = window.record(ViolationType.REACH, 5, 100_000_000L, 1_000_000_000L, 250_000_000L);
        test.assertTrue(reach.counted() && reach.points() == 7, "Different checks carry different weights");
        test.assertTrue(window.points(1_000_000_000L, 1_000_000_000L) == 5, "Old points expire at the exact rolling boundary");
        test.assertTrue(window.byType(1_000_000_000L, 1_000_000_000L).get(ViolationType.REACH) == 5
                && !window.byType(1_000_000_000L, 1_000_000_000L).containsKey(ViolationType.FASTPLACE), "Breakdown excludes expired checks");
        test.assertTrue(window.points(1_100_000_000L, 1_000_000_000L) == 0, "All expired points disappear");
        var zero = window.record(ViolationType.ROTATION, 0, 1_200_000_000L, 1_000_000_000L, 250_000_000L);
        test.assertTrue(zero.counted() && zero.points() == 0, "Zero weight still produces an alert without points");
        window.clear();
        test.assertTrue(window.record(ViolationType.REACH, 5, 1_200_000_000L, 1_000_000_000L, 250_000_000L).counted(),
                "Clearing a session also clears repeat-warning suppression");
        test.succeed();
    }

    @GameTest
    public void weightedKickUsesEveryCountedWarningAndDisconnectsOnlyOnce(GameTestHelper test) {
        Fixture f = new Fixture(test);
        var config = DodoConfig.getInstance();
        int oldThreshold = AntiCheatSettings.number(AntiCheatSettings.THRESHOLD);
        boolean oldDisabled = config.getSetting("anticheat_disable_kick", false);
        boolean oldMonitor = config.getSetting("anticheat_log_only", false);
        try {
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, 5);
            config.setSetting("anticheat_disable_kick", false);
            config.setSetting("anticheat_log_only", false);
            f.connection.packets.clear();
            AntiCheat.violation(f.player, ViolationType.COMBAT, "test placement");
            for (int i = 0; i < 100; i++) AntiCheat.violation(f.player, ViolationType.COMBAT, "same packet burst");
            test.assertFalse(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket),
                    "Repeated detections below the weighted threshold cannot cause a kick");
            AntiCheat.violation(f.player, ViolationType.REACH, "test reach");
            test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket kick
                    && kick.reason().getString().contains("7/5")), "Combined weights cause a real disconnect packet with the score");
            AntiCheat.violation(f.player, ViolationType.INVENTORY, "after kick");
            test.assertTrue(f.connection.packets.stream().filter(p -> p instanceof ClientboundDisconnectPacket).count() == 1,
                    "A threshold crossing disconnects only once per connection");
        } finally {
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, oldThreshold);
            config.setSetting("anticheat_disable_kick", oldDisabled);
            config.setSetting("anticheat_log_only", oldMonitor);
            AntiCheat.remove(f.player);
        }
        test.succeed();
    }

    @GameTest
    public void disabledKickAndMonitorModeNeverKickAndMonitorScoresDoNotCarryOver(GameTestHelper test) {
        Fixture disabled = new Fixture(test), monitor = new Fixture(test);
        var config = DodoConfig.getInstance();
        int oldThreshold = AntiCheatSettings.number(AntiCheatSettings.THRESHOLD);
        boolean oldDisabled = config.getSetting("anticheat_disable_kick", false);
        boolean oldMonitor = config.getSetting("anticheat_log_only", false);
        try {
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, 1);
            config.setSetting("anticheat_disable_kick", true);
            config.setSetting("anticheat_log_only", false);
            AntiCheat.violation(disabled.player, ViolationType.REACH, "disabled kick");
            test.assertFalse(disabled.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket), "Kick toggle disables disconnects");
            config.setSetting("anticheat_disable_kick", false);
            config.setSetting("anticheat_log_only", true);
            AntiCheat.violation(monitor.player, ViolationType.FLY, "monitor fly");
            test.assertFalse(monitor.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket), "Monitor mode cannot kick");
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, 8);
            config.setSetting("anticheat_log_only", false);
            AntiCheat.violation(monitor.player, ViolationType.REACH, "new enforcement session");
            test.assertFalse(monitor.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket), "Monitor scores do not punish later enforcement");
            AntiCheat.violation(monitor.player, ViolationType.INVENTORY, "enforced inventory");
            test.assertTrue(monitor.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket), "Current enforcement scores kick at the configured threshold");
        } finally {
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, oldThreshold);
            config.setSetting("anticheat_disable_kick", oldDisabled);
            config.setSetting("anticheat_log_only", oldMonitor);
            AntiCheat.remove(disabled.player); AntiCheat.remove(monitor.player);
        }
        test.succeed();
    }

    @GameTest
    public void selectedNonOperatorReceivesAllCountedWarningsAndOfflineNamesBindToUuid(GameTestHelper test) {
        Fixture offender = new Fixture(test), receiver = new Fixture(test), other = new Fixture(test);
        var config = DodoConfig.getInstance();
        boolean oldAlerts = config.getSetting("anticheat_alerts", false);
        var players = test.getLevel().getServer().getPlayerList().getPlayers();
        players.add(receiver.player); players.add(other.player);
        String identity = receiver.player.getUUID().toString();
        try {
            config.setSetting("anticheat_alerts", false);
            config.addAntiCheatAlertReceiver(identity, receiver.player.getGameProfile().name());
            receiver.connection.packets.clear(); other.connection.packets.clear();
            AntiCheat.violation(offender.player, ViolationType.FASTPLACE, "selected receiver test");
            AntiCheat.violation(offender.player, ViolationType.REACH, "second check within console throttle");
            long messages = receiver.connection.packets.stream().filter(p -> p instanceof ClientboundSystemChatPacket chat
                    && chat.content().getString().startsWith("[AntiCheat]")).count();
            test.assertTrue(messages == 2, "Every counted warning reaches selected non-ops even during console throttling");
            test.assertFalse(other.connection.packets.stream().anyMatch(p -> p instanceof ClientboundSystemChatPacket chat
                    && chat.content().getString().startsWith("[AntiCheat]")), "Unselected non-operators do not receive private alerts");
            config.removeAntiCheatAlertReceiver(identity);
            config.addAntiCheatAlertReceiver("name:anticheattest", "AntiCheatTest");
            test.assertTrue(config.resolveAntiCheatAlertReceiver(receiver.player.getUUID(), "AntiCheatTest"), "Offline name resolves on join");
            test.assertTrue(config.receivesAntiCheatAlerts(receiver.player.getUUID(), "RenamedWatcher"), "UUID-bound subscription survives a later rename");
            test.assertFalse(config.getAntiCheatAlertReceivers().containsKey("name:anticheattest"), "Resolved names cannot silently subscribe a different future UUID");
        } finally {
            players.remove(receiver.player); players.remove(other.player);
            config.removeAntiCheatAlertReceiver(identity);
            config.removeAntiCheatAlertReceiver("name:anticheattest");
            config.setSetting("anticheat_alerts", oldAlerts);
            AntiCheat.remove(offender.player);
        }
        test.succeed();
    }

    @GameTest
    public void numericPolicyWeightsAndAlertReceiverCommandsPersist(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        var server = test.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack();
        int oldThreshold = AntiCheatSettings.number(AntiCheatSettings.THRESHOLD);
        int oldWeight = AntiCheatSettings.weight(ViolationType.FASTPLACE);
        String receiver = "OfflineWatcher";
        try {
            test.assertTrue(dispatcher.execute("dodosmpplugin settings set anticheat anticheat_kick_threshold 50", source) == 1
                    && AntiCheatSettings.number(AntiCheatSettings.THRESHOLD) == 50, "Integer policy command applies immediately");
            test.assertTrue(dispatcher.execute("dodosmpplugin settings set anticheat anticheat_weight_fastplace 7", source) == 1
                    && AntiCheatSettings.weight(ViolationType.FASTPLACE) == 7, "Per-check weights are configurable");
            test.assertTrue(dispatcher.execute("dodosmpplugin settings add anticheat alerts " + receiver, source) == 1,
                    "Offline alert receiver can be added");
            String saved = java.nio.file.Files.readString(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("dodosmp.json"));
            var json = com.google.gson.JsonParser.parseString(saved).getAsJsonObject();
            test.assertTrue(json.getAsJsonObject("numeric_settings").get("anticheat_weight_fastplace").getAsInt() == 7,
                    "Numeric weights are persisted separately from legacy booleans");
            test.assertTrue(json.getAsJsonObject("anticheat_alert_receivers").has("name:offlinewatcher"), "Offline receiver persists across restart");
            boolean rejected = false;
            try { dispatcher.execute("dodosmpplugin settings set anticheat anticheat_kick_threshold 0", source); }
            catch (CommandSyntaxException expected) { rejected = true; }
            test.assertTrue(rejected && AntiCheatSettings.number(AntiCheatSettings.THRESHOLD) == 50, "Out-of-range policy values are rejected");
            test.assertTrue(dispatcher.execute("dodosmpplugin settings remove anticheat alerts offlinewatcher", source) == 1
                    && !config.getAntiCheatAlertReceivers().containsKey("name:offlinewatcher"), "Receiver removal is case-insensitive");
        } finally {
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, oldThreshold);
            config.setNumericSetting(ViolationType.FASTPLACE.settingKey(), oldWeight);
            config.removeAntiCheatAlertReceiver(receiver);
            config.save();
        }
        test.succeed();
    }

    @GameTest
    public void pointCommandsInspectAndResetOnlyWarningState(GameTestHelper test) throws Exception {
        Fixture f = new Fixture(test);
        var server = test.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack();
        var players = server.getPlayerList().getPlayers();
        players.add(f.player);
        try {
            AntiCheat.violation(f.player, ViolationType.COMBAT, "points command test");
            AntiCheat.violation(f.player, ViolationType.REACH, "points breakdown test");
            var before = AntiCheat.warningStatus(f.player);
            test.assertTrue(before.points() == 7 && before.byType().get(ViolationType.COMBAT) == 2
                    && before.byType().get(ViolationType.REACH) == 5, "Read shows the weighted sum and breakdown");
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat points AntiCheatTest", source) == 1,
                    "Point inspection accepts online player names");
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat points " + f.player.getUUID(), source) == 1,
                    "Point inspection accepts UUIDs");
            test.assertTrue(AntiCheat.warningStatus(f.player).points() == 7, "Inspecting points never clears them");
            AntiCheat.mining(f.player).start(f.target, Blocks.STONE.defaultBlockState());
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat reset AntiCheatTest", source) == 1,
                    "Reset command succeeds");
            test.assertTrue(AntiCheat.warningStatus(f.player).points() == 0 && AntiCheat.warningStatus(f.player).byType().isEmpty(),
                    "Reset clears total and per-check points");
            test.assertTrue(f.target.equals(AntiCheat.mining(f.player).position()), "Reset preserves non-warning check state");
            AntiCheat.violation(f.player, ViolationType.REACH, "after reset");
            test.assertTrue(AntiCheat.warningStatus(f.player).points() == 5, "Reset also clears repeat-warning suppression");
            for (String command : new String[]{"points AntiCheatTest", "reset AntiCheatTest", "ignore add OtherPlayer", "ignore list"}) {
                boolean denied = false;
                try { dispatcher.execute("dodosmpplugin anticheat " + command, f.player.createCommandSourceStack()); }
                catch (CommandSyntaxException expected) { denied = true; }
                test.assertTrue(denied, "Non-operators cannot run administrative anticheat commands");
            }
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat points OfflinePlayer", source) == 1
                    && dispatcher.execute("dodosmpplugin anticheat reset OfflinePlayer", source) == 1,
                    "Offline players correctly have no connection-local points");
        } finally { players.remove(f.player); AntiCheat.remove(f.player); }
        test.succeed();
    }

    @GameTest
    public void ignoredPlayersBypassChecksPointsAndKickWithoutLosingAlertSubscription(GameTestHelper test) {
        Fixture f = new Fixture(test), other = new Fixture(test);
        var config = DodoConfig.getInstance();
        String identity = f.player.getUUID().toString();
        int oldThreshold = AntiCheatSettings.number(AntiCheatSettings.THRESHOLD);
        try {
            AntiCheat.violation(f.player, ViolationType.REACH, "before ignore");
            config.addAntiCheatIgnoredPlayer(identity, f.player.getGameProfile().name());
            config.addAntiCheatAlertReceiver(identity, f.player.getGameProfile().name());
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, 1);
            f.connection.packets.clear();
            test.assertFalse(AntiCheat.active(f.player), "Ignored player is exempt from check dispatch");
            test.assertTrue(AntiCheat.warningStatus(f.player).ignored() && AntiCheat.warningStatus(f.player).points() == 0,
                    "Ignored status clears old points");
            test.assertFalse(AntiCheat.violation(f.player, ViolationType.FLY, "ignored direct violation"), "Ignored violations are not enforced");
            test.assertTrue(AntiCheat.blockReach(f.player, f.target.offset(100, 0, 0)), "Ignored reach is bypassed");
            test.assertTrue(PacketChecks.rotation(f.player, new ServerboundMovePlayerPacket.Rot(0, 120, false, false)), "Ignored rotation is bypassed");
            test.assertTrue(PacketChecks.abilities(f.player, true), "Ignored ability check leaves vanilla handling intact");
            test.assertTrue(PacketChecks.inventory(f.player, click(f, 32000, 127, ClickType.SWAP)), "Ignored inventory check is bypassed");
            test.assertTrue(PacketChecks.vehicle(f.player, new ServerboundMoveVehiclePacket(new Vec3(Double.NaN, 0, 0), 0, 0, false)),
                    "Ignored vehicle check leaves vanilla validation intact");
            AntiCheat.placed(f.player);
            test.assertTrue(AntiCheat.canPlace(f.player), "Ignored FastPlace is bypassed");
            test.assertTrue(AntiCheat.receivesAlerts(f.player), "Being ignored does not remove a selected receiver subscription");
            test.assertFalse(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket
                    || p instanceof ClientboundSystemChatPacket chat && chat.content().getString().startsWith("[AntiCheat]")),
                    "Ignored actions neither kick nor emit warning alerts");
            test.assertTrue(AntiCheat.active(other.player), "Other players remain protected");
        } finally {
            config.removeAntiCheatIgnoredPlayer(identity); config.removeAntiCheatAlertReceiver(identity);
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, oldThreshold);
            AntiCheat.remove(f.player); AntiCheat.remove(other.player);
        }
        test.succeed();
    }

    @GameTest
    public void ignoreCommandsPersistResolveOfflineNamesAndReenableChecks(GameTestHelper test) throws Exception {
        Fixture f = new Fixture(test);
        var server = test.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack();
        var config = DodoConfig.getInstance();
        var players = server.getPlayerList().getPlayers();
        String identity = f.player.getUUID().toString();
        players.add(f.player);
        try {
            AntiCheat.violation(f.player, ViolationType.COMBAT, "before ignore command");
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat ignore add AntiCheatTest", source) == 1,
                    "Online player can be ignored by name");
            test.assertTrue(config.getAntiCheatIgnoredPlayers().containsKey(identity) && AntiCheat.warningStatus(f.player).points() == 0,
                    "Online ignore is UUID-bound and clears points immediately");
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat ignore list", source) == 1, "Ignore list command exists");
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat ignore remove " + identity, source) == 1,
                    "Ignored online player can be removed by UUID");
            test.assertTrue(AntiCheat.active(f.player), "Removing ignore immediately restores protection");
            AntiCheat.violation(f.player, ViolationType.COMBAT, "new session after ignore removal");
            test.assertTrue(AntiCheat.warningStatus(f.player).points() == 2, "Reenabled checks start with fresh points");
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat ignore add OfflineIgnored", source) == 1,
                    "Offline names can be ignored");
            String saved = java.nio.file.Files.readString(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("dodosmp.json"));
            test.assertTrue(com.google.gson.JsonParser.parseString(saved).getAsJsonObject()
                    .getAsJsonObject("anticheat_ignored_players").has("name:offlineignored"), "Ignore entry persists to disk");
            UUID resolved = UUID.randomUUID();
            test.assertTrue(config.resolveAntiCheatIgnoredPlayer(resolved, "OfflineIgnored"), "Offline exemption binds to UUID on join");
            test.assertTrue(config.isAntiCheatIgnored(resolved, "ChangedName")
                    && !config.isAntiCheatIgnored(UUID.randomUUID(), "OfflineIgnored"), "UUID binding survives rename without exempting another account");
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat ignore remove offlineignored", source) == 1,
                    "Removal by stored name is case-insensitive");
            test.assertFalse(config.isAntiCheatIgnored(resolved, "ChangedName"), "Resolved offline entry is removed");
            var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse("dodosmpplugin anticheat points ", source)).get().getList();
            test.assertTrue(suggestions.stream().anyMatch(s -> s.getText().equals("AntiCheatTest")), "Point commands suggest online names");
        } finally {
            players.remove(f.player); config.removeAntiCheatIgnoredPlayer(identity);
            config.removeAntiCheatIgnoredPlayer("OfflineIgnored"); config.save(); AntiCheat.remove(f.player);
        }
        test.succeed();
    }

    @GameTest
    public void ignoredSurvivalAndCreativeCanActuallyPlaceWithoutFastPlaceRestrictions(GameTestHelper test) {
        var config = DodoConfig.getInstance();
        for (GameType mode : new GameType[]{GameType.SURVIVAL, GameType.CREATIVE}) {
            Fixture f = new Fixture(test);
            String identity = f.player.getUUID().toString();
            try {
                f.player.setGameMode(mode);
                config.addAntiCheatIgnoredPlayer(identity, f.player.getGameProfile().name());
                BlockPos second = f.target.south();
                f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
                f.level().setBlock(second, Blocks.STONE.defaultBlockState(), 3);
                ItemStack stack = new ItemStack(Items.COBBLESTONE, 64);
                f.player.setItemSlot(EquipmentSlot.MAINHAND, stack);
                for (BlockPos support : new BlockPos[]{f.target, second}) {
                    test.assertTrue(f.player.gameMode.useItemOn(f.player, f.level(), stack, InteractionHand.MAIN_HAND,
                            placePacket(support, InteractionHand.MAIN_HAND, 1).getHitResult()).consumesAction(), "Ignored placement succeeds in " + mode);
                    test.assertTrue(f.level().getBlockState(support.above()).is(Blocks.COBBLESTONE), "Ignored placement really changes the world");
                }
                test.assertTrue(AntiCheat.warningStatus(f.player).points() == 0, "Ignored placements do not score warnings");
            } finally { config.removeAntiCheatIgnoredPlayer(identity); AntiCheat.remove(f.player); }
        }
        test.succeed();
    }

    @GameTest
    public void repeatedIllegalMovementIsBlockedAfterEveryAcknowledgedSetback(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().addNewPlayer(f.player);
        try {
            f.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            Vec3 start = f.player.position();
            for (int attempt = 0; attempt < 5; attempt++) {
                f.player.tickCount++;
                f.player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(start.add(8, 0, 0), false, false));
                test.assertTrue(f.player.position().distanceToSqr(start) < .001,
                        "Illegal packet cannot move the real server player, including after correction " + attempt);
                var correction = (ClientboundPlayerPositionPacket) f.connection.packets.stream()
                        .filter(p -> p instanceof ClientboundPlayerPositionPacket).reduce((a, b) -> b).orElseThrow();
                f.player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(correction.id()));
            }
            test.assertTrue(f.connection.packets.stream().filter(p -> p instanceof ClientboundPlayerPositionPacket).count() >= 5,
                    "Each fresh illegal packet is corrected rather than receiving teleport immunity");
            f.player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(start.add(.1, 0, 0), false, false));
            test.assertTrue(f.player.getX() > start.x, "Normal movement remains possible after corrections");
        } finally {
            f.level().removePlayerImmediately(f.player, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            AntiCheat.remove(f.player);
        }
        test.succeed();
    }

    @GameTest
    public void oscillatingFlightCannotResetTheAirborneTimer(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.base.below(), Blocks.STONE.defaultBlockState(), 3);
        Vec3 ground = f.player.position();
        AntiCheat.movementTick(f.player);
        boolean returned = false;
        for (int tick = 0; tick < 140; tick++) {
            f.player.tickCount++;
            f.player.setPos(ground.add(0, tick % 2 == 0 ? 5 : 4.9, 0));
            AntiCheat.movementTick(f.player);
            if (f.player.position().distanceToSqr(ground) < .001) { returned = true; break; }
        }
        test.assertTrue(returned, "Oscillating fly packets are returned to a real supported position");
        AntiCheat.remove(f.player);
        test.succeed();
    }

    @GameTest
    public void attackPacketsCannotDamageThroughWallsOrBeyondCurrentReach(GameTestHelper test) {
        Fixture f = new Fixture(test);
        var target = EntityType.ZOMBIE.create(f.level(), EntitySpawnReason.COMMAND);
        test.assertTrue(target != null, "Target mob created");
        target.setNoAi(true);
        target.setPos(f.player.position().add(2, 0, 0));
        f.level().addFreshEntity(target);
        f.level().addNewPlayer(f.player);
        try {
            f.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            f.player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
            f.player.getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(20);
            float health = target.getHealth();
            wall(f);
            f.player.connection.handleInteract(ServerboundInteractPacket.createAttackPacket(target, false));
            test.assertTrue(target.getHealth() == health, "Through-wall attack causes no actual damage");
            for (int y = 0; y <= 3; y++) for (int z = -1; z <= 1; z++) {
                f.level().setBlock(f.base.offset(1, y, z), Blocks.AIR.defaultBlockState(), 3);
            }
            target.setPos(f.player.position().add(4.2, 0, 0));
            f.player.connection.handleInteract(ServerboundInteractPacket.createAttackPacket(target, false));
            test.assertTrue(target.getHealth() == health, "Extended-reach packet causes no actual damage");
            target.setPos(f.player.position().add(2, 0, 0));
            f.player.connection.handleInteract(ServerboundInteractPacket.createAttackPacket(target, false));
            test.assertTrue(target.getHealth() < health, "Legal attack still damages the target using server attributes");
        } finally {
            target.discard();
            f.level().removePlayerImmediately(f.player, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            AntiCheat.remove(f.player);
        }
        test.succeed();
    }

    @GameTest
    public void enforceCommandEnablesPreventionWithoutRemovingExemptions(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        var source = test.getLevel().getServer().createCommandSourceStack();
        var dispatcher = test.getLevel().getServer().getCommands().getDispatcher();
        var old = new java.util.LinkedHashMap<>(config.getSettings());
        boolean oldFeature = config.isEnabled("anticheat");
        int oldInterval = AntiCheatSettings.number(AntiCheatSettings.PLACE_INTERVAL);
        try {
            config.setEnabled("anticheat", false);
            config.setSetting("anticheat_log_only", true);
            config.setSetting("anticheat_disable_fastplace", true);
            config.setSetting("anticheat_disable_movement", true);
            config.setSetting("anticheat_disable_kick", true);
            config.setNumericSetting(AntiCheatSettings.PLACE_INTERVAL, 50);
            config.addAntiCheatIgnoredPlayer("name:enforceexempt", "EnforceExempt");
            test.assertTrue(dispatcher.execute("dodosmpplugin anticheat enforce", source) == 1, "Admin can activate prevention in one command");
            test.assertTrue(config.isEnabled("anticheat") && AntiCheat.enforcing(), "Master feature and actual blocking are enabled");
            test.assertFalse(config.getSettings().entrySet().stream()
                    .anyMatch(entry -> entry.getKey().startsWith("anticheat_disable_") && entry.getValue()),
                    "Previously disabled checks and kicks are enabled");
            test.assertTrue(AntiCheatSettings.number(AntiCheatSettings.PLACE_INTERVAL) >= 200, "FastBlocks cannot retain a relaxed 50ms interval");
            test.assertTrue(config.getAntiCheatIgnoredPlayers().containsKey("name:enforceexempt"), "Admin-selected exemptions are preserved");
            String saved = java.nio.file.Files.readString(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("dodosmp.json"));
            test.assertFalse(com.google.gson.JsonParser.parseString(saved).getAsJsonObject()
                    .getAsJsonObject("settings").get("anticheat_log_only").getAsBoolean(), "Blocking mode survives restart");
            Fixture unprivileged = new Fixture(test);
            boolean denied = false;
            try { dispatcher.execute("dodosmpplugin anticheat enforce", unprivileged.player.createCommandSourceStack()); }
            catch (CommandSyntaxException expected) { denied = true; }
            test.assertTrue(denied, "Non-operators cannot change enforcement policy");
        } finally {
            config.setEnabled("anticheat", oldFeature);
            new java.util.ArrayList<>(config.getSettings().keySet()).stream()
                    .filter(key -> key.startsWith("anticheat_disable_") || key.equals("anticheat_log_only"))
                    .forEach(key -> config.setSetting(key, old.getOrDefault(key, false)));
            config.setNumericSetting(AntiCheatSettings.PLACE_INTERVAL, oldInterval);
            config.removeAntiCheatIgnoredPlayer("EnforceExempt");
            config.save();
        }
        test.succeed();
    }

    @GameTest
    public void manualPlacementBurstsAndBunchedVanillaPacketsAreAllowed(GameTestHelper test) {
        var manual = new PlacementCadence();
        for (int click = 0; click < 6; click++) {
            long now = click * 20_000_000L;
            test.assertTrue(manual.ready(now, 200, 6), "Six quick legitimate clicks fit within the manual burst");
            manual.placed(now, 200, 6);
        }
        test.assertTrue(manual.ready(300_000_000L, 200, 6), "Burst budget recovers without a rigid per-click delay");
        var delayed = new PlacementCadence();
        for (long now : new long[]{0, 550_000_000L, 550_000_000L, 550_000_000L, 800_000_000L}) {
            test.assertTrue(delayed.ready(now, 200, 6), "Lag-bunched vanilla placement packets remain valid");
            delayed.placed(now, 200, 6);
        }
        var warning = new PlacementCadence();
        for (int i = 0; i < 10; i++) test.assertFalse(warning.warnForRejection(0), "A single delayed batch never counts as sustained abuse");
        test.assertTrue(warning.warnForRejection(500_000_000L), "Warnings require repeated overruns over time");
        test.assertFalse(warning.warnForRejection(3_000_000_000L), "Old overruns expire after a quiet period");
        test.succeed();
    }

    @GameTest
    public void fastPlaceCannotKickByDefaultEvenWithAnOldHighConfiguredWeight(GameTestHelper test) {
        Fixture normal = new Fixture(test), optedIn = new Fixture(test);
        var config = DodoConfig.getInstance();
        int oldThreshold = AntiCheatSettings.number(AntiCheatSettings.THRESHOLD);
        int oldWeight = AntiCheatSettings.weight(ViolationType.FASTPLACE);
        boolean oldPunish = config.getSetting("anticheat_fastplace_punish", false);
        boolean oldDisabled = config.getSetting("anticheat_disable_kick", false);
        boolean oldMonitor = config.getSetting("anticheat_log_only", false);
        try {
            config.setSetting("anticheat_fastplace_punish", false);
            config.setSetting("anticheat_disable_kick", false);
            config.setSetting("anticheat_log_only", false);
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, 1);
            config.setNumericSetting(ViolationType.FASTPLACE.settingKey(), 100);
            for (int i = 0; i < 100; i++) AntiCheat.violation(normal.player, ViolationType.FASTPLACE, "rapid manual placement");
            test.assertTrue(AntiCheat.warningStatus(normal.player).points() == 0, "Legacy FastPlace weight does not punish without opt-in");
            test.assertFalse(normal.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket),
                    "FastPlace alone cannot cause a default kick");
            config.setSetting("anticheat_fastplace_punish", true);
            AntiCheat.violation(optedIn.player, ViolationType.FASTPLACE, "explicit strict server policy");
            test.assertTrue(optedIn.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket),
                    "An admin can explicitly opt back into weighted FastPlace punishment");
        } finally {
            config.setNumericSetting(AntiCheatSettings.THRESHOLD, oldThreshold);
            config.setNumericSetting(ViolationType.FASTPLACE.settingKey(), oldWeight);
            config.setSetting("anticheat_fastplace_punish", oldPunish);
            config.setSetting("anticheat_disable_kick", oldDisabled);
            config.setSetting("anticheat_log_only", oldMonitor);
            AntiCheat.remove(normal.player); AntiCheat.remove(optedIn.player);
        }
        test.succeed();
    }

    @GameTest
    public void actualQuickManualPlacementsSucceedWithoutWarningPoints(GameTestHelper test) {
        Fixture f = new Fixture(test);
        BlockPos second = f.target.south();
        f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
        f.level().setBlock(second, Blocks.STONE.defaultBlockState(), 3);
        ItemStack stack = new ItemStack(Items.COBBLESTONE, 64);
        f.player.setItemSlot(EquipmentSlot.MAINHAND, stack);
        for (BlockPos support : new BlockPos[]{f.target, second}) {
            test.assertTrue(f.player.gameMode.useItemOn(f.player, f.level(), stack, InteractionHand.MAIN_HAND,
                    placePacket(support, InteractionHand.MAIN_HAND, 1).getHitResult()).consumesAction(),
                    "Ordinary consecutive manual placement changes the real world");
            test.assertTrue(f.level().getBlockState(support.above()).is(Blocks.COBBLESTONE), "Manual block is really placed");
        }
        test.assertTrue(stack.getCount() == 62 && AntiCheat.warningStatus(f.player).points() == 0,
                "Two real quick placements consume exactly two items without warning points");
        test.assertFalse(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundDisconnectPacket), "Ordinary manual burst is not kicked");
        AntiCheat.remove(f.player);
        test.succeed();
    }

    private static final class Fixture {
        final BlockPos base, target;
        final ServerPlayer player;
        final RecordingConnection connection = new RecordingConnection();

        Fixture(GameTestHelper test) {
            base = test.absolutePos(new BlockPos(2, 3, 2));
            target = base.offset(2, 1, 0);
            // Explicit empty space keeps these tests independent of world terrain.
            for (int x = -1; x <= 10; x++) for (int y = 0; y <= 10; y++) for (int z = -1; z <= 1; z++) {
                test.getLevel().setBlock(base.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3);
            }
            GameProfile profile = new GameProfile(UUID.randomUUID(), "AntiCheatTest");
            player = new ServerPlayer(test.getLevel().getServer(), test.getLevel(), profile, ClientInformation.createDefault());
            new ServerGamePacketListenerImpl(test.getLevel().getServer(), connection, player,
                    CommonListenerCookie.createInitial(profile, false));
            player.setPos(base.getX() + .5, base.getY(), base.getZ() + .5);
            player.setGameMode(GameType.SURVIVAL);
            player.setOnGround(true);
            // Like a joined client, the observer must receive its chunk before
            // anti-xray forwards later block corrections from the anti-cheat.
            AntiXrayFeature.resetBudgets();
            var chunk = test.getLevel().getChunkAt(target);
            player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk, test.getLevel().getLightEngine(), null, null));
        }

        net.minecraft.server.level.ServerLevel level() { return player.level(); }

        void action(ServerboundPlayerActionPacket.Action action) {
            player.gameMode.handleBlockBreakAction(target, action, Direction.WEST, level().getMaxY(), 0);
        }
    }

    private static final class RecordingConnection extends Connection {
        final List<Packet<?>> packets = new ArrayList<>();
        RecordingConnection() { super(PacketFlow.SERVERBOUND); }
        @Override public void send(Packet<?> packet, ChannelFutureListener callback, boolean flush) { packets.add(packet); }
        // Packet assertions simulate the disconnect; fake observers have no Netty session to tear down.
        @Override public void handleDisconnection() {}
    }
}

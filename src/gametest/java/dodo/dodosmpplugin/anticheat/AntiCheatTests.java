package dodo.dodosmpplugin.anticheat;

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
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerAbilitiesPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.AttackRange;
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
        test.assertTrue(AntiCheat.useBlock(f.player, stack, hit), "Normal placement accepted");
        int rejected = 0;
        for (int i = 0; i < 30; i++) if (!AntiCheat.useBlock(f.player, stack, hit)) rejected++;
        test.assertTrue(rejected >= 20, "Fast-place burst is capped");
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
            f.player.setPos(f.player.getX(), f.player.getY() + 6, f.player.getZ());
            f.player.fallDistance = 5;
            f.player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(
                    f.player.position().add(0, -1, 0), true, false));
            test.assertFalse(f.player.onGround(), "Packet mixin discards unsupported ground flag");
            test.assertTrue(f.player.fallDistance >= 5, "Falling distance is retained for vanilla landing damage");
        } finally {
            f.level().removePlayerImmediately(f.player, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
        }
        test.succeed();
    }

    @GameTest
    public void packetFloodCancellationAcknowledgesPredictions(GameTestHelper test) {
        Fixture f = new Fixture(test);
        f.level().setBlock(f.target, Blocks.STONE.defaultBlockState(), 3);
        ItemStack stack = new ItemStack(Items.COBBLESTONE, 64);
        f.player.setItemSlot(EquipmentSlot.MAINHAND, stack);
        for (int i = 0; i < 80; i++) AntiCheat.rate(f.player, AntiCheat.Rate.PACKET, "packets");
        var hit = new BlockHitResult(Vec3.atCenterOf(f.target).add(-.5, 0, 0), Direction.WEST, f.target, false);
        f.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, hit, 17));
        f.player.connection.tick();
        test.assertTrue(stack.getCount() == 64, "Flooded action cannot consume an item");
        test.assertTrue(f.level().getBlockState(f.target.west()).isAir(), "Flooded action cannot place a block");
        test.assertTrue(f.connection.packets.stream().anyMatch(p -> p instanceof ClientboundBlockChangedAckPacket ack
                && ack.sequence() == 17), "Cancelled action still acknowledges client prediction");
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

    private static void wall(Fixture f) {
        for (int y = 0; y <= 3; y++) for (int z = -1; z <= 1; z++) {
            f.level().setBlock(f.base.offset(1, y, z), Blocks.STONE.defaultBlockState(), 3);
        }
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
    }
}

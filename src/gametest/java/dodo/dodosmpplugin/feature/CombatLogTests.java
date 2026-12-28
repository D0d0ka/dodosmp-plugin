package dodo.dodosmpplugin.feature;

import com.mojang.authlib.GameProfile;
import dodo.dodosmpplugin.DodoConfig;
import io.netty.channel.ChannelFutureListener;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;

import java.util.UUID;

public final class CombatLogTests {
    @GameTest
    public void combatLifecycleAndDisconnectDrops(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(CombatLogFeature.ID);
        int duration = CombatLogFeature.number(CombatLogFeature.DURATION);
        int distance = CombatLogFeature.number(CombatLogFeature.MAX_DISTANCE);
        var level = test.getLevel();
        boolean keep = level.getGameRules().get(GameRules.KEEP_INVENTORY);
        var a = player(test, "CombatA", 0);
        var b = player(test, "CombatB", 2);
        var c = player(test, "CombatC", 3);
        long now = System.nanoTime();
        try {
            config.setEnabled(CombatLogFeature.ID, true);
            config.setNumericSetting(CombatLogFeature.DURATION, 30);
            config.setNumericSetting(CombatLogFeature.MAX_DISTANCE, 5);
            var source = level.damageSources().playerAttack(a);
            CombatLogFeature.onDamage(a, source, now);
            test.assertFalse(CombatLogFeature.tagged(a, now), "Self damage does not tag");
            c.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.ENDER_PEARL));
            Items.ENDER_PEARL.use(level, c, net.minecraft.world.InteractionHand.MAIN_HAND);
            test.assertFalse(CombatLogFeature.tagged(c, now), "Actual pearl outside combat does not tag");
            // Exercise the real Fabric AFTER_DAMAGE hook, including projectile ownership.
            b.hurtServer(level, source, 1);
            test.assertTrue(CombatLogFeature.tagged(a, now), "Attacker tagged through damage event");
            test.assertTrue(CombatLogFeature.tagged(b, now), "Victim tagged through damage event");
            var arrow = net.minecraft.world.entity.EntityType.ARROW.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
            test.assertTrue(arrow != null, "Arrow created");
            CombatLogFeature.onDamage(c, level.damageSources().arrow(arrow, a), now);
            test.assertTrue(CombatLogFeature.tagged(c, now), "Projectile shooter tags victim");
            // Seed an almost-expired tag and exercise the real pearl-use mixin.
            CombatLogFeature.onDamage(c, source, now - 29_000_000_000L);
            c.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.ENDER_PEARL));
            Items.ENDER_PEARL.use(level, c, net.minecraft.world.InteractionHand.MAIN_HAND);
            test.assertTrue(CombatLogFeature.tagged(c, now + 20_000_000_000L), "Actual pearl use refreshes tag");
            CombatLogFeature.refreshPearl(c, now + 20_000_000_000L);
            test.assertTrue(CombatLogFeature.tagged(c, now + 49_000_000_000L), "Pearl restores full duration");
            test.assertFalse(CombatLogFeature.tagged(c, now + 50_000_000_000L), "Pearl tag expires at maximum duration");
            test.assertFalse(CombatLogFeature.tagged(a, now + 31_000_000_000L), "Pearl only refreshes thrower");
            CombatLogFeature.onDamage(b, source, now + 20_000_000_000L);
            test.assertTrue(CombatLogFeature.tagged(b, now + 31_000_000_000L), "New hit refreshes duration");
            test.assertTrue(CombatLogFeature.tagged(c, now + 31_000_000_000L), "Other opponent keeps own pearl deadline");
            var before = b.position();
            var above = before.add(0, 100, 0);
            b.setPos(above);
            CombatLogFeature.update(now);
            test.assertTrue(b.position().distanceToSqr(above) < 0.001, "Height difference does not trigger rollback");
            b.setPos(above.add(10, 0, 0));
            CombatLogFeature.update(now);
            test.assertTrue(b.position().distanceToSqr(above) < 0.001, "Height difference does not increase X allowance");
            b.setPos(above.add(0, 0, 10));
            CombatLogFeature.update(now);
            test.assertTrue(b.position().distanceToSqr(above) < 0.001, "Height difference does not increase Z allowance");
            b.setPos(a.position().add(3, 100, 4));
            CombatLogFeature.update(now);
            test.assertTrue(b.position().distanceToSqr(a.position().add(3, 100, 4)) < 0.001,
                    "Diagonal X/Z distance exactly at the limit is allowed regardless of height");
            b.setPos(before);
            CombatLogFeature.update(now);
            b.setPos(before.add(10, 0, 0));
            CombatLogFeature.update(now);
            test.assertTrue(b.position().distanceToSqr(before) < 0.001, "Distance escape rolls back");
            config.setNumericSetting(CombatLogFeature.MAX_DISTANCE, 0);
            b.setPos(before.add(10, 0, 0));
            CombatLogFeature.update(now);
            test.assertTrue(b.position().distanceToSqr(before) > 90, "Zero permits escape");
            config.setEnabled(CombatLogFeature.ID, false);
            CombatLogFeature.update(now);
            CombatLogFeature.disconnect(c, now);
            test.assertTrue(c.isAlive(), "Disabled feature does not punish");
            config.setEnabled(CombatLogFeature.ID, true);
            CombatLogFeature.onDamage(c, source, now);
            CombatLogFeature.disconnect(c, now + 30_000_000_000L);
            test.assertTrue(c.isAlive(), "Expired tag does not punish");
            CombatLogFeature.onDamage(b, source, now);
            level.getGameRules().set(GameRules.KEEP_INVENTORY, true, level.getServer());
            b.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 7));
            b.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
            b.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            b.containerMenu.setCarried(new ItemStack(Items.EMERALD, 3));
            CombatLogFeature.disconnect(b, now);
            test.assertFalse(b.isAlive(), "Combat logout kills despite totem and keepInventory");
            test.assertTrue(b.getInventory().isEmpty(), "Inventory and equipment cleared");
            int diamonds = 0, helmets = 0, totems = 0, emeralds = 0;
            for (var entity : level.getAllEntities()) {
                if (entity instanceof ItemEntity item && item.distanceToSqr(b) < 16) {
                    var stack = item.getItem();
                    if (stack.is(Items.DIAMOND)) diamonds += stack.getCount();
                    if (stack.is(Items.DIAMOND_HELMET)) helmets += stack.getCount();
                    if (stack.is(Items.TOTEM_OF_UNDYING)) totems += stack.getCount();
                    if (stack.is(Items.EMERALD)) emeralds += stack.getCount();
                }
            }
            test.assertTrue(diamonds == 7 && helmets == 1 && totems == 1 && emeralds == 3,
                    "All inventory, armor, offhand and cursor items drop exactly once: "
                            + diamonds + "/" + helmets + "/" + totems + "/" + emeralds);
            CombatLogFeature.disconnect(b, now);
            test.assertFalse(CombatLogFeature.tagged(a, now), "Disconnect removes opponent's tag");
            CombatLogFeature.onDamage(c, source, now);
            test.assertTrue(a.actionBar.startsWith("In combat: 30s | ") && c.actionBar.startsWith("In combat: 30s | "),
                    "Both players immediately receive the English action bar timer");
            test.assertTrue(a.actionBar.endsWith("Opponent: CombatC") && c.actionBar.endsWith("Opponent: CombatA"),
                    "Action bar identifies each player's opponent");
            CombatLogFeature.update(now + 1_000_000_000L);
            test.assertTrue(c.actionBar.startsWith("In combat: 29s | "), "Countdown decreases once per second");
            int sent = c.actionBarCount;
            CombatLogFeature.update(now + 1_050_000_000L);
            test.assertTrue(c.actionBarCount == sent, "Unchanged countdown does not spam packets each tick");
            CombatLogFeature.refreshPearl(c, now + 10_000_000_000L);
            test.assertTrue(c.actionBar.startsWith("In combat: 30s | ") && a.actionBar.startsWith("In combat: 20s | "),
                    "Pearl immediately resets only the thrower's action bar");
            CombatLogFeature.update(now + 30_000_000_000L);
            test.assertTrue(a.actionBar.equals("Combat ended. You can log out safely.")
                    && c.actionBar.startsWith("In combat: 10s | "), "Each player's timer expires independently");
            CombatLogFeature.update(now + 40_000_000_000L);
            test.assertTrue(c.actionBar.equals("Combat ended. You can log out safely."), "Expired countdown is replaced");
            CombatLogFeature.onDamage(c, source, now);
            CombatLogFeature.onDamage(b = player(test, "CombatD", 2), source, now + 5_000_000_000L);
            test.assertTrue(a.actionBar.startsWith("In combat: 30s | ") && c.actionBar.startsWith("In combat: 25s | "),
                    "Multiple opponents display the longest remaining timer");
            test.assertTrue(a.actionBar.endsWith("Opponents: CombatC, CombatD"),
                    "Opponent list refreshes immediately even when the displayed seconds stay the same");
            config.setEnabled(CombatLogFeature.ID, false);
            CombatLogFeature.update(now + 5_000_000_000L);
            test.assertTrue(a.actionBar.equals("Combat ended. You can log out safely."),
                    "Disabling the module removes the countdown");
            verifyPearlLandings(test);

        } finally {
            config.setEnabled(CombatLogFeature.ID, false);
            CombatLogFeature.update(now);
            config.setEnabled(CombatLogFeature.ID, enabled);
            config.setNumericSetting(CombatLogFeature.DURATION, duration);
            config.setNumericSetting(CombatLogFeature.MAX_DISTANCE, distance);
            level.getGameRules().set(GameRules.KEEP_INVENTORY, keep, level.getServer());
        }
        test.succeed();
    }

    private static void verifyPearlLandings(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        config.setEnabled(CombatLogFeature.ID, true);
        config.setNumericSetting(CombatLogFeature.MAX_DISTANCE, 5);
        var level = test.getLevel();
        var owner = player(test, "PearlOwner", 2);
        var opponent = player(test, "PearlOpponent", 0);
        var other = player(test, "OtherOpponent", -2);
        owner.setPos(owner.position().add(0, 60, 0));
        opponent.setPos(opponent.position().add(0, 60, 0));
        other.setPos(other.position().add(0, 60, 0));
        long now = System.nanoTime();
        CombatLogFeature.onDamage(owner, level.damageSources().playerAttack(opponent), now);
        var target = opponent.position().add(30, 20, 40);
        var destination = new net.minecraft.world.level.portal.TeleportTransition(level, target,
                net.minecraft.world.phys.Vec3.ZERO, 0, 0,
                net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING);
        var clipped = CombatLogFeature.pearlDestination(owner, destination, now);
        double dx = clipped.position().x - opponent.getX();
        double dz = clipped.position().z - opponent.getZ();
        test.assertTrue(Math.abs(dx * dx + dz * dz - 25) < 0.0001,
                "Out-of-area pearl clips to the horizontal circle boundary");
        test.assertTrue(clipped.position().distanceToSqr(owner.position()) > 1
                && clipped.position().y == target.y, "Boundary differs from origin and preserves landing height");
        var inside = destination.withPosition(opponent.position().add(3, 100, 4));
        test.assertTrue(CombatLogFeature.pearlDestination(owner, inside, now) == inside,
                "In-area pearl preserves its original destination regardless of height");
        test.assertTrue(CombatLogFeature.pearlDestination(owner, destination, now + 30_000_000_000L) == destination,
                "Expired combat does not limit pearl destinations");
        config.setNumericSetting(CombatLogFeature.MAX_DISTANCE, 0);
        test.assertTrue(CombatLogFeature.pearlDestination(owner, destination, now) == destination,
                "Disabled distance limit permits normal pearl teleportation");
        config.setNumericSetting(CombatLogFeature.MAX_DISTANCE, 5);

        // Invoke the real impact method to verify the mixin runs before vanilla teleportation.
        impactPearl(owner, level, target);
        dx = owner.getX() - opponent.getX();
        dz = owner.getZ() - opponent.getZ();
        test.assertTrue(Math.abs(dx * dx + dz * dz - 25) < 0.0001,
                "Actual pearl impact teleports to the boundary");
        var landed = owner.position();
        CombatLogFeature.update(System.nanoTime());
        test.assertTrue(owner.position().distanceToSqr(landed) < 0.0001,
                "Normal combat movement checks retain the pearl's boundary landing");
        test.assertTrue(owner.getHealth() == 15, "Vanilla pearl damage is preserved");
        var nether = level.getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        test.assertTrue(nether != null, "Nether available for cross-dimension pearl");
        var crossDimension = new net.minecraft.world.level.portal.TeleportTransition(nether, target,
                net.minecraft.world.phys.Vec3.ZERO, 0, 0,
                net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING);
        var stayed = CombatLogFeature.pearlDestination(owner, crossDimension, now);
        test.assertTrue(stayed.newLevel() == level && stayed.position().equals(landed),
                "Cross-dimension pearl stays at current position in current dimension");
        owner.invulnerableTime = 0;
        impactPearl(owner, nether, target);
        test.assertTrue(owner.level() == level && owner.position().distanceToSqr(landed) < 0.0001,
                "Actual cross-dimension pearl impact leaves owner in place");

        owner.setPos(opponent.position().add(2, 0, 0));
        CombatLogFeature.update(now);
        CombatLogFeature.onDamage(owner, level.damageSources().playerAttack(other), now);
        clipped = CombatLogFeature.pearlDestination(owner, destination.withPosition(opponent.position().add(30, 0, 0)), now);
        test.assertTrue(Math.abs(clipped.position().x - (opponent.getX() + 3)) < 0.0001,
                "Multiple opponents clamp pearl to the first boundary, respecting all active fights");
    }

    private static void impactPearl(ServerPlayer owner, net.minecraft.server.level.ServerLevel level,
                                    net.minecraft.world.phys.Vec3 target) throws Exception {
        var pearl = new net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl(
                level, owner, new ItemStack(Items.ENDER_PEARL));
        pearl.setPos(target);
        pearl.setOldPosAndRot();
        var hit = new net.minecraft.world.phys.BlockHitResult(target, net.minecraft.core.Direction.UP,
                BlockPos.containing(target), false);
        var method = pearl.getClass().getDeclaredMethod("onHit", net.minecraft.world.phys.HitResult.class);
        method.setAccessible(true);
        method.invoke(pearl, hit);
    }

    private static final class TestPlayer extends ServerPlayer {
        String actionBar = "";
        int actionBarCount;
        TestPlayer(net.minecraft.server.level.ServerLevel level, GameProfile profile) {
            super(level.getServer(), level, profile, ClientInformation.createDefault());
        }
    }

    private static TestPlayer player(GameTestHelper test, String name, int offset) {
        var profile = new GameProfile(UUID.randomUUID(), name);
        var level = test.getLevel();
        var player = new TestPlayer(level, profile);
        var connection = new Connection(PacketFlow.SERVERBOUND) {
            @Override public boolean isConnected() { return true; }
            @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
                if (packet instanceof net.minecraft.network.protocol.game.ClientboundSystemChatPacket bar && bar.overlay()) {
                    player.actionBar = bar.content().getString();
                    player.actionBarCount++;
                }
            }
        };
        new ServerGamePacketListenerImpl(level.getServer(), connection, player, CommonListenerCookie.createInitial(profile, false));
        // Real clients acknowledge loading before PvP damage is accepted in 1.21.11.
        player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        var pos = test.absolutePos(new BlockPos(1, 3, 1));
        player.setPos(pos.getX() + offset, pos.getY(), pos.getZ());
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }
}

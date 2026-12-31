package dodo.dodosmpplugin.feature;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.anticheat.AntiCheat;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

public final class BotTests {
    @GameTest(maxTicks = 40)
    public void hotbarScytheSwapBypassesPracticeBotShield(GameTestHelper test) {
        var config = DodoConfig.getInstance();
        boolean botsEnabled = config.isEnabled(BotFeature.ID);
        boolean scythesEnabled = config.isEnabled("scythe");
        config.setEnabled(BotFeature.ID, true);
        config.setEnabled("scythe", true);
        var level = test.getLevel();
        for (int x = 0; x < 8; x++) for (int z = 0; z < 8; z++)
            test.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
        var start = test.absolutePos(new BlockPos(3, 2, 3)).getBottomCenter();
        var attacker = targetPlayer(test, "ScytheSwapTarget");
        attacker.setPos(start.add(0, 0, 2));
        attacker.setYRot(180);
        attacker.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE).setBaseValue(4);
        attacker.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED).setBaseValue(1024);
        var bot = BotFeature.spawn(level, start, 0, 0, "DodoSwapBot", null,
                dodo.dodosmpplugin.bot.BotAi.STUNSLAM_PRACTICE);
        test.runAfterDelay(7, () -> {
            try {
                new dodo.dodosmpplugin.bot.StunslamPracticeController().tick(bot);
                test.assertTrue(bot.isBlocking(), "Practice bot has an active vanilla shield");
                var sword = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD);
                attacker.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, sword);
                bot.invulnerableTime = 0;
                float health = bot.getHealth();
                attacker.attack(bot);
                test.assertTrue(bot.getHealth() == health, "Practice bot blocks a normal frontal sword hit");

                var scythe = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_HOE);
                ScytheFeature.updateRange(scythe);
                attacker.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, scythe);
                bot.invulnerableTime = 0;
                attacker.attack(bot);
                test.assertTrue(bot.getHealth() < health, "Direct scythe bypasses practice bot shield");

                attacker.getInventory().setItem(0, scythe);
                attacker.getInventory().setItem(1, sword);
                attacker.getInventory().setSelectedSlot(0);
                attacker.doTick();
                attacker.connection.handleSetCarriedItem(
                        new net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket(1));
                test.assertTrue(attacker.getMainHandItem() == sword && !attacker.isUsingItem(),
                        "Real hotbar packet swaps to sword without an active use stack");
                bot.setHealth(bot.getMaxHealth());
                bot.invulnerableTime = 0;
                health = bot.getHealth();
                attacker.attack(bot);
                test.assertTrue(bot.getHealth() < health, "Hotbar attribute swap bypasses practice bot shield");

                attacker.doTick();
                bot.setHealth(bot.getMaxHealth());
                bot.invulnerableTime = 0;
                health = bot.getHealth();
                attacker.attack(bot);
                test.assertTrue(bot.getHealth() == health, "Ordinary sword blocks again after equipment updates");

                // Match the reported setup: scythe in hotbar 2, mace in hotbar 1.
                var mace = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.MACE);
                attacker.getInventory().setItem(1, scythe);
                attacker.getInventory().setItem(0, mace);
                attacker.getInventory().setSelectedSlot(1);
                attacker.doTick();
                attacker.connection.handleSetCarriedItem(
                        new net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket(0));
                attacker.fallDistance = 2;
                attacker.setOnGround(false);
                test.assertTrue(mace.getItem().getItemDamageSource(attacker)
                                .is(net.minecraft.world.damagesource.DamageTypes.MACE_SMASH),
                        "Falling swapped mace uses the distinct mace smash damage type");
                bot.setHealth(bot.getMaxHealth());
                bot.invulnerableTime = 0;
                health = bot.getHealth();
                attacker.attack(bot);
                test.assertTrue(bot.getHealth() < health, "Scythe 2 to mace 1 smash bypasses practice bot shield");

                attacker.doTick();
                attacker.fallDistance = 2;
                bot.setHealth(bot.getMaxHealth());
                bot.invulnerableTime = 0;
                health = bot.getHealth();
                attacker.attack(bot);
                test.assertTrue(bot.getHealth() == health, "Unswapped mace smash remains blockable");
            } finally {
                BotFeature.remove(bot);
                attacker.discard();
                config.setEnabled(BotFeature.ID, botsEnabled);
                config.setEnabled("scythe", scythesEnabled);
            }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 40)
    public void practiceAiFacesNearestPlayerAndUsesShield(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(BotFeature.ID);
        config.setEnabled(BotFeature.ID, true);
        var level = test.getLevel();
        var start = test.absolutePos(new BlockPos(3, 2, 3)).getBottomCenter();
        for (int x = 0; x < 8; x++) for (int z = 0; z < 8; z++)
            test.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
        var near = targetPlayer(test, "NearTarget");
        var far = targetPlayer(test, "FarTarget");
        near.setPos(start.add(0, 0, -2));
        far.setPos(start.add(4, 0, 0));
        near.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        far.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        var bot = BotFeature.spawn(level, start, 0, 0, "DodoShieldBot", null,
                dodo.dodosmpplugin.bot.BotAi.STUNSLAM_PRACTICE);
        var idle = BotFeature.spawn(level, start.add(0, 0, 1), 0, 0, "DodoIdleBot", null);
        Runnable cleanup = () -> {
            BotFeature.remove(bot);
            BotFeature.remove(idle);
            near.discard();
            far.discard();
            config.setEnabled(BotFeature.ID, enabled);
        };
        try {
            test.assertTrue(bot.getOffhandItem().is(net.minecraft.world.item.Items.SHIELD), "Practice bot receives a shield");
            test.assertTrue(bot.isUsingItem(), "Practice bot raises shield on spawn");
            test.assertTrue(idle.getOffhandItem().isEmpty() && !idle.isUsingItem(), "Default AI remains idle");
            var dispatcher = level.getServer().getCommands().getDispatcher();
            var source = level.getServer().createCommandSourceStack();
            for (String command : java.util.List.of("spawn Name", "spawn Name idle", "spawn Name stunslam_practice")) {
                var parsed = dispatcher.parse("dodosmpplugin bot " + command, source);
                test.assertTrue(parsed.getExceptions().isEmpty() && !parsed.getReader().canRead(), "AI command parses: " + command);
            }
            var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse("dodosmpplugin bot spawn Name ", source)).get();
            test.assertTrue(suggestions.getList().stream().anyMatch(s -> s.getText().equals("stunslam_practice")),
                    "AI mode is offered after player name");
            test.assertTrue(dispatcher.execute("dodosmpplugin bot spawn Name unknown_ai", source) == 0,
                    "Unknown AI is rejected before spawning");
        } catch (Exception | Error failure) {
            cleanup.run();
            throw failure;
        }
        test.runAfterDelay(7, () -> {
            try {
                test.assertTrue(bot.isBlocking(), "Shield becomes active with vanilla use delay");
                var towardNear = near.getEyePosition().subtract(bot.getEyePosition()).normalize();
                test.assertTrue(bot.getLookAngle().dot(towardNear) > 0.99, "Looks at nearest human instead of closer bot");
                bot.invulnerableTime = 0;
                float health = bot.getHealth();
                bot.hurtServer(level, level.damageSources().playerAttack(near), 4);
                test.assertTrue(bot.getHealth() == health, "Raised shield blocks an actual frontal hit");
                bot.getCooldowns().addCooldown(bot.getOffhandItem(), 4);
                bot.stopUsingItem();
                near.setPos(start.add(10, 0, 0));
                far.setPos(start.add(2, 1, 0));
            } catch (RuntimeException | Error failure) {
                cleanup.run();
                throw failure;
            }
        });
        test.runAfterDelay(9, () -> {
            try {
                test.assertFalse(bot.isUsingItem(), "AI respects shield stun cooldown");
                var towardFar = far.getEyePosition().subtract(bot.getEyePosition()).normalize();
                // Control runs before physics; the blocked hit is still lifting the bot this tick.
                test.assertTrue(bot.getLookAngle().dot(towardFar) > 0.97, "Tracks a new nearest player's eyes during knockback");
            } catch (RuntimeException | Error failure) {
                cleanup.run();
                throw failure;
            }
        });
        test.runAfterDelay(18, () -> {
            try {
                test.assertTrue(bot.isBlocking(), "AI raises shield again after stun and normal blocking delay");
                near.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
                far.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
                bot.setYRot(37);
                bot.setXRot(12);
                new dodo.dodosmpplugin.bot.StunslamPracticeController().tick(bot);
                test.assertTrue(bot.getYRot() == 37 && bot.getXRot() == 12, "Spectators and other bots are not targets");
                test.assertTrue(bot.isUsingItem(), "Keeps shield raised without a target");
            } finally {
                cleanup.run();
            }
            test.succeed();
        });
    }

    private static net.minecraft.server.level.ServerPlayer targetPlayer(GameTestHelper test, String name) {
        var level = test.getLevel();
        var profile = new GameProfile(UUID.randomUUID(), name);
        // Vanilla's mock-server-player helper always reports creative, even after setGameMode.
        // Use a real ServerPlayer so spectator filtering exercises actual game-mode semantics.
        var player = new net.minecraft.server.level.ServerPlayer(level.getServer(), level, profile,
                net.minecraft.server.level.ClientInformation.createDefault());
        var connection = new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND) {
            @Override public boolean isConnected() { return true; }
            @Override public void send(net.minecraft.network.protocol.Packet<?> packet,
                    io.netty.channel.ChannelFutureListener listener, boolean flush) {}
        };
        new net.minecraft.server.network.ServerGamePacketListenerImpl(level.getServer(), connection, player,
                net.minecraft.server.network.CommonListenerCookie.createInitial(profile, false));
        player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        level.addNewPlayer(player);
        return player;
    }

    @GameTest(maxTicks = 40)
    public void actualMeleeRetainsKnockbackAndScythePull(GameTestHelper test) {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(BotFeature.ID);
        boolean scytheEnabled = config.isEnabled("scythe");
        config.setEnabled(BotFeature.ID, true);
        config.setEnabled("scythe", true);
        var level = test.getLevel();
        for (int x = 0; x < 8; x++) for (int z = 0; z < 8; z++)
            test.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
        var start = test.absolutePos(new BlockPos(3, 2, 3)).getBottomCenter();
        var bot = BotFeature.spawn(level, start, 0, 0, "DodoHitBot", null);
        var attacker = test.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        try {
            attacker.setPos(start.add(0, 0, 2));
            attacker.setYRot(180);
            attacker.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE).setBaseValue(2);
            attacker.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED).setBaseValue(1024);
            var sword = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_SWORD);
            attacker.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, sword);
            bot.invulnerableTime = 0;
            bot.setOnGround(true);
            bot.setDeltaMovement(Vec3.ZERO);
            float health = bot.getHealth();
            attacker.attack(bot);
            test.assertTrue(bot.getHealth() < health, "Actual melee attack damages bot");
            Vec3 plain = bot.getDeltaMovement();
            test.assertTrue(plain.z < -0.1 && plain.y > 0, "Actual sword hit retains outward/upward knockback");

            var knockback = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                    .getOrThrow(net.minecraft.world.item.enchantment.Enchantments.KNOCKBACK);
            sword.enchant(knockback, 2);
            bot.invulnerableTime = 0;
            bot.setHealth(bot.getMaxHealth());
            bot.setDeltaMovement(Vec3.ZERO);
            attacker.attack(bot);
            test.assertTrue(bot.getDeltaMovement().z < plain.z, "Knockback enchantment strengthens bot impulse");

            var hoe = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_HOE);
            hoe.enchant(knockback, 2);
            ScytheFeature.updateRange(hoe);
            attacker.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, hoe);
            attacker.setPos(start.add(0, 2, 2));
            bot.invulnerableTime = 0;
            bot.setHealth(bot.getMaxHealth());
            bot.setDeltaMovement(Vec3.ZERO);
            attacker.attack(bot);
            test.assertTrue(bot.getDeltaMovement().z > 0.1 && bot.getDeltaMovement().y > 0.4,
                    "Elevated enchanted scythe retains inward/upward pull on bot");

            // Leave a real sword hit running through normal server physics, not a manually assigned impulse.
            attacker.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, sword);
            attacker.setPos(start.add(0, 0, 2));
            bot.invulnerableTime = 0;
            bot.setHealth(bot.getMaxHealth());
            bot.setDeltaMovement(Vec3.ZERO);
            attacker.attack(bot);
        } catch (RuntimeException | Error failure) {
            BotFeature.remove(bot);
            attacker.discard();
            config.setEnabled(BotFeature.ID, enabled);
            config.setEnabled("scythe", scytheEnabled);
            throw failure;
        }
        test.runAfterDelay(5, () -> {
            try {
                test.assertTrue(bot.getZ() < start.z - 0.2, "Melee knockback moves bot across server ticks");
                test.assertTrue(bot.getY() > start.y, "Melee knockback lifts bot off ground");
            } finally {
                BotFeature.remove(bot);
                attacker.discard();
                config.setEnabled(BotFeature.ID, enabled);
                config.setEnabled("scythe", scytheEnabled);
            }
            test.succeed();
        });
    }

    @GameTest(maxTicks = 160)
    public void physicalPlayerLifecycle(GameTestHelper test) {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(BotFeature.ID);
        config.setEnabled(BotFeature.ID, true);
        var level = test.getLevel();
        for (int x = 0; x < 8; x++) for (int z = 0; z < 8; z++)
            test.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
        var start = test.absolutePos(new BlockPos(3, 5, 3)).getBottomCenter();
        UUID accountId = UUID.randomUUID();
        var texture = new Property("textures", "test-skin-value", "test-signature");
        var skin = new GameProfile(accountId, "SkinAccount",
                new PropertyMap(ImmutableMultimap.of("textures", texture)));
        var bot = BotFeature.spawn(level, start, 0, 0, "DodoTestBot", skin);
        var ticks = new AtomicInteger();
        bot.setController(player -> ticks.incrementAndGet());
        test.assertTrue(bot.getGameProfile().properties().get("textures").contains(texture), "Signed skin property preserved");
        test.assertTrue(bot.isModelPartShown(net.minecraft.world.entity.player.PlayerModelPart.HAT), "Skin outer layers are visible");
        test.assertFalse(accountId.equals(bot.getUUID()), "Bot uses its own UUID");
        test.assertTrue(level.getServer().getPlayerList().getPlayer(bot.getUUID()) == bot, "Bot is a tracked online player");
        test.assertTrue(level.getEntity(bot.getUUID()) == bot, "Bot has a physical entity");
        test.assertTrue(AntiCheat.ignored(bot), "Server-controlled movement bypasses client anticheat");
        test.assertTrue(level.getServer().services().nameToIdCache().get(bot.getUUID()).isEmpty(), "Bot does not pollute account cache");
        boolean duplicateRejected = false;
        try { BotFeature.spawn(level, start, 0, 0, "dodotestbot", null); }
        catch (IllegalArgumentException expected) { duplicateRejected = true; }
        test.assertTrue(duplicateRejected, "Duplicate names are case insensitive");

        test.runAfterDelay(25, () -> {
            test.assertTrue(bot.getY() < start.y - 2, "Gravity moves the bot without client packets");
            test.assertTrue(bot.onGround(), "Bot collides with floor");
            test.assertTrue(Math.abs(bot.getY() - (start.y - 3)) < 0.05, "Bot stands on top of floor");
            test.assertTrue(ticks.get() >= 24 && ticks.get() <= 26, "Controller runs once per server tick");
            bot.setDeltaMovement(new Vec3(0.35, 0.3, 0));
        });
        test.runAfterDelay(32, () -> {
            test.assertTrue(bot.getX() > start.x + 0.2, "Bot responds to physical impulses");
        });
        test.runAfterDelay(70, () -> {
            float health = bot.getHealth();
            bot.hurtServer(level, level.damageSources().generic(), 2);
            test.assertTrue(bot.getHealth() < health, "Bot takes damage");
            BotFeature.remove(bot);
            test.assertTrue(bot.isRemoved(), "Removal removes physical entity");
            test.assertTrue(level.getServer().getPlayerList().getPlayer(bot.getUUID()) == null, "Removal clears player list");
            var replacement = BotFeature.spawn(level, start, 0, 0, "DodoTestBot", null);
            test.assertTrue(replacement.getGameProfile().properties().isEmpty(), "Unknown profile uses default skin");
            replacement.connection.disconnect(net.minecraft.network.chat.Component.literal("Test kick"));
        });
        test.runAfterDelay(73, () -> {
            test.assertTrue(level.getServer().getPlayerList().getPlayer(bot.getUUID()) == null, "Kick removes bot without socket callbacks");
            var replacement = BotFeature.spawn(level, start, 0, 0, "DodoTestBot", null);
            replacement.invulnerableTime = 0;
            replacement.hurtServer(level, level.damageSources().genericKill(), 1000);
        });
        test.runAfterDelay(76, () -> {
            test.assertTrue(level.getServer().getPlayerList().getPlayer(bot.getUUID()) == null, "Dead bots are cleaned up");
            BotFeature.spawn(level, start, 0, 0, "DodoTestBot", null);
            config.setEnabled(BotFeature.ID, false);
        });
        test.runAfterDelay(79, () -> {
            test.assertTrue(level.getServer().getPlayerList().getPlayer(bot.getUUID()) == null, "Feature disable cleans up bots");
            config.setEnabled(BotFeature.ID, enabled);
            test.succeed();
        });
    }
}

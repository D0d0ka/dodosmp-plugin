package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BlocksAttacks;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.stream.Stream;

public final class ScytheShieldTests {
    @GameTest
    public void swappedScytheReachAlsoReversesShieldDirection(GameTestHelper test) {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled("scythe");
        var level = test.getLevel();
        var attacker = test.makeMockPlayer(GameType.SURVIVAL);
        var defender = EntityType.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
        test.assertTrue(defender != null, "Swap defender can be created");
        try {
            config.setEnabled("scythe", true);
            var origin = test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
            defender.setPos(origin.getX(), origin.getY(), origin.getZ());
            attacker.setPos(origin.getX(), origin.getY(), origin.getZ() + 4);
            ItemStack shield = new ItemStack(Items.SHIELD);
            var blocking = shield.get(DataComponents.BLOCKS_ATTACKS);
            shield.set(DataComponents.BLOCKS_ATTACKS, new BlocksAttacks(0,
                    blocking.disableCooldownScale(), blocking.damageReductions(), blocking.itemDamage(),
                    blocking.bypassedBy(), blocking.blockSound(), blocking.disableSound()));
            defender.setItemSlot(EquipmentSlot.OFFHAND, shield);
            defender.startUsingItem(InteractionHand.OFF_HAND);
            var source = level.damageSources().playerAttack(attacker);

            for (var hoe : List.of(Items.WOODEN_HOE, Items.STONE_HOE, Items.COPPER_HOE,
                    Items.IRON_HOE, Items.GOLDEN_HOE, Items.DIAMOND_HOE, Items.NETHERITE_HOE)) {
                ItemStack scythe = new ItemStack(hoe);
                ScytheFeature.updateRange(scythe);
                attacker.setItemInHand(InteractionHand.MAIN_HAND, scythe);
                attacker.startUsingItem(InteractionHand.MAIN_HAND);
                // Preserve vanilla's active use stack while swapping the damage weapon.
                ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
                attacker.setItemInHand(InteractionHand.MAIN_HAND, sword);
                test.assertTrue(attacker.getActiveItem() == scythe
                                && attacker.entityAttackRange().equals(scythe.get(DataComponents.ATTACK_RANGE)),
                        "Vanilla swap retains the active scythe's reach: " + hoe);
                test.assertTrue(attacker.getWeaponItem() == sword,
                        "Swap retains the sword as the damage weapon");
                defender.setYHeadRot(0);
                test.assertTrue(defender.applyItemBlocking(level, source, 4) == 0,
                        "Swapped sword bypasses a shield facing the attacker: " + hoe);
                defender.setYHeadRot(180);
                test.assertTrue(defender.applyItemBlocking(level, source, 4) == 4,
                        "Facing away blocks the swapped hit: " + hoe);
                test.assertTrue(source.getSourcePosition().equals(attacker.position()),
                        "Swap preserves the real damage source position");

                config.setEnabled("scythe", false);
                defender.setYHeadRot(0);
                test.assertTrue(defender.applyItemBlocking(level, source, 4) == 4,
                        "Disabled scythes do not grant swapped shield bypass");
                config.setEnabled("scythe", true);
                attacker.stopUsingItem();
                test.assertTrue(defender.applyItemBlocking(level, source, 4) == 4,
                        "Releasing the active scythe restores the sword's shield direction");
            }
            // Merely carrying a scythe in the other hand does not transfer its reach or angle.
            attacker.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.IRON_HOE));
            test.assertTrue(defender.applyItemBlocking(level, source, 4) == 4,
                    "Idle offhand scythe does not grant shield bypass");
            attacker.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SPEAR));
            attacker.startUsingItem(InteractionHand.MAIN_HAND);
            attacker.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_SWORD));
            test.assertTrue(defender.applyItemBlocking(level, source, 4) == 4,
                    "Swapped spear reach does not gain scythe shield bypass");
            attacker.stopUsingItem();
        } finally {
            defender.discard();
            attacker.discard();
            config.setEnabled("scythe", enabled);
        }
        test.succeed();
    }

    @GameTest
    public void knockbackFromTableAndAnvilHonorsScytheToggle(GameTestHelper test) {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled("scythe");
        var player = test.makeMockPlayer(GameType.SURVIVAL);
        var knockback = test.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(Enchantments.KNOCKBACK);
        var tableEnchantments = test.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(net.minecraft.tags.EnchantmentTags.IN_ENCHANTING_TABLE);
        try {
            for (boolean scythesEnabled : new boolean[] {true, false}) {
                config.setEnabled("scythe", scythesEnabled);
                for (var hoe : List.of(Items.WOODEN_HOE, Items.STONE_HOE, Items.COPPER_HOE,
                        Items.IRON_HOE, Items.GOLDEN_HOE, Items.DIAMOND_HOE, Items.NETHERITE_HOE)) {
                    ItemStack stack = new ItemStack(hoe);
                    for (int level = 1; level <= 2; level++) {
                        int power = knockback.value().getMinCost(level);
                        var candidates = EnchantmentHelper.getAvailableEnchantmentResults(
                                power, stack, Stream.of(knockback));
                        int expectedLevel = level;
                        test.assertTrue(candidates.stream().anyMatch(candidate -> candidate.level() == expectedLevel)
                                        == scythesEnabled,
                                "Table candidate Knockback " + level + " honors toggle: " + hoe);
                    }
                    // Exercise the table's full weighted selection, including its registry tag.
                    boolean selected = false;
                    var random = RandomSource.create(12345);
                    for (int attempt = 0; attempt < 256; attempt++) {
                        var enchantments = EnchantmentHelper.selectEnchantment(random, stack, 30,
                                tableEnchantments.stream());
                        selected |= enchantments.stream().anyMatch(candidate -> candidate.enchantment().is(Enchantments.KNOCKBACK));
                    }
                    test.assertTrue(selected == scythesEnabled, "Table selects Knockback only for enabled scythes: " + hoe);

                    var anvil = new AnvilMenu(0, player.getInventory());
                    var book = new ItemStack(Items.ENCHANTED_BOOK);
                    book.enchant(knockback, 1);
                    anvil.getSlot(0).set(stack.copy());
                    anvil.getSlot(1).set(book);
                    anvil.createResult();
                    var result = anvil.getSlot(2).getItem();
                    test.assertTrue(EnchantmentHelper.getItemEnchantmentLevel(knockback, result)
                                    == (scythesEnabled ? 1 : 0),
                            "Anvil book application honors toggle: " + hoe);
                    if (scythesEnabled) {
                        anvil.getSlot(0).set(result.copy());
                        anvil.getSlot(1).set(book.copy());
                        anvil.createResult();
                        test.assertTrue(EnchantmentHelper.getItemEnchantmentLevel(knockback,
                                        anvil.getSlot(2).getItem()) == 2,
                                "Anvil upgrades Knockback I to II: " + hoe);
                    }
                }
                test.assertTrue(knockback.value().canEnchant(new ItemStack(Items.IRON_SWORD)),
                        "Sword Knockback remains available");
                test.assertTrue(!knockback.value().canEnchant(new ItemStack(Items.IRON_PICKAXE)),
                        "Other tools do not gain Knockback");
            }
        } finally {
            player.discard();
            config.setEnabled("scythe", enabled);
        }
        test.succeed();
    }

    @GameTest
    public void elevatedShieldDirectionPreservesUpwardPull(GameTestHelper test) {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled("scythe");
        try {
            config.setEnabled("scythe", true);
            for (double height : new double[] {1, 3}) {
                for (boolean grounded : new boolean[] {true, false}) {
                    var noShield = elevatedHit(test, height, grounded, false, 0, 0);
                    var frontShield = elevatedHit(test, height, grounded, true, 0, 0);
                    var rearShield = elevatedHit(test, height, grounded, true, 180, 0);
                    var enchanted = elevatedHit(test, height, grounded, true, 0, 2);
                    test.assertTrue(frontShield.damage > 0, "Elevated scythe bypasses shield facing attacker");
                    test.assertTrue(rearShield.damage == 0, "Facing away blocks elevated scythe damage");
                    test.assertTrue(frontShield.velocity.y > (grounded ? 0.4 : 0),
                            "Elevated hit pulls upward on ground and in midair");
                    test.assertTrue(frontShield.velocity.z > 0, "Pull points toward the real attacker");
                    test.assertTrue(frontShield.velocity.distanceTo(noShield.velocity) < 1.0E-6
                                    && Math.abs(frontShield.damage - noShield.damage) < 1.0E-6,
                            "A bypassed shield changes neither damage nor the upward pull");
                    test.assertTrue(enchanted.velocity.y > frontShield.velocity.y,
                            "Knockback enchantment strengthens upward pull through front shield");
                }
            }
        } finally {
            config.setEnabled("scythe", enabled);
        }
        test.succeed();
    }

    private record HitResult(float damage, Vec3 velocity) {}

    private static HitResult elevatedHit(GameTestHelper test, double height, boolean grounded,
                                         boolean raisedShield, float yaw, int knockbackLevel) {
        var level = test.getLevel();
        var attacker = test.makeMockPlayer(GameType.SURVIVAL);
        var defender = EntityType.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
        test.assertTrue(defender != null, "Elevated-hit defender can be created");
        try {
            var origin = test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
            defender.setPos(origin.getX(), origin.getY(), origin.getZ());
            defender.setOnGround(grounded);
            defender.setDeltaMovement(Vec3.ZERO);
            defender.setYHeadRot(yaw);
            defender.setXRot(-45); // Looking up must not change the horizontal shield hemisphere.
            attacker.setPos(origin.getX(), origin.getY() + height, origin.getZ() + 2);
            attacker.setOnGround(false);
            attacker.setYRot(180);
            attacker.getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(6);
            // Make the first mock attack fully charged without simulating unrelated player ticks.
            attacker.getAttribute(Attributes.ATTACK_SPEED).setBaseValue(1024);
            ItemStack hoe = new ItemStack(Items.IRON_HOE);
            if (knockbackLevel > 0) {
                hoe.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(Enchantments.KNOCKBACK), knockbackLevel);
            }
            ScytheFeature.updateRange(hoe);
            attacker.setItemInHand(InteractionHand.MAIN_HAND, hoe);
            if (raisedShield) {
                ItemStack shield = new ItemStack(Items.SHIELD);
                var blocking = shield.get(DataComponents.BLOCKS_ATTACKS);
                shield.set(DataComponents.BLOCKS_ATTACKS, new BlocksAttacks(0,
                        blocking.disableCooldownScale(), blocking.damageReductions(), blocking.itemDamage(),
                        blocking.bypassedBy(), blocking.blockSound(), blocking.disableSound()));
                defender.setItemSlot(EquipmentSlot.OFFHAND, shield);
                defender.startUsingItem(InteractionHand.OFF_HAND);
            }
            float before = defender.getHealth();
            // Exercise the real attack -> shield -> base and enchanted knockback path.
            attacker.attack(defender);
            return new HitResult(before - defender.getHealth(), defender.getDeltaMovement());
        } finally {
            defender.discard();
            attacker.discard();
        }
    }

    @GameTest
    public void shieldBlocksScytheFromOppositeDirection(GameTestHelper test) {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled("scythe");
        var level = test.getLevel();
        var attacker = test.makeMockPlayer(GameType.SURVIVAL);
        var defender = EntityType.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
        test.assertTrue(defender != null, "Defender can be created");
        var origin = test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
        defender.setPos(origin.getX(), origin.getY(), origin.getZ());
        attacker.setPos(origin.getX(), origin.getY(), origin.getZ() + 3);
        ItemStack shield = new ItemStack(Items.SHIELD);
        var blocking = shield.get(DataComponents.BLOCKS_ATTACKS);
        // Isolate direction from the normal five-tick shield activation delay.
        shield.set(DataComponents.BLOCKS_ATTACKS, new BlocksAttacks(0,
                blocking.disableCooldownScale(), blocking.damageReductions(), blocking.itemDamage(),
                blocking.bypassedBy(), blocking.blockSound(), blocking.disableSound()));
        defender.setItemSlot(EquipmentSlot.OFFHAND, shield);
        defender.startUsingItem(InteractionHand.OFF_HAND);
        try {
            config.setEnabled("scythe", true);
            for (var hoe : List.of(Items.WOODEN_HOE, Items.STONE_HOE, Items.COPPER_HOE,
                    Items.IRON_HOE, Items.GOLDEN_HOE, Items.DIAMOND_HOE, Items.NETHERITE_HOE)) {
                attacker.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(hoe));
                var source = level.damageSources().playerAttack(attacker);
                defender.setYHeadRot(0);
                test.assertTrue(defender.applyItemBlocking(level, source, 4) == 0,
                        "Facing scythe attacker does not block: " + hoe);
                defender.setYHeadRot(180);
                test.assertTrue(defender.applyItemBlocking(level, source, 4) == 4,
                        "Facing away blocks scythe: " + hoe);
                test.assertTrue(source.getSourcePosition().equals(attacker.position()),
                        "Real damage source position stays unchanged");
            }
            attacker.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
            var source = level.damageSources().playerAttack(attacker);
            defender.setYHeadRot(0);
            test.assertTrue(defender.applyItemBlocking(level, source, 4) == 4, "Sword blocks normally in front");
            defender.setYHeadRot(180);
            test.assertTrue(defender.applyItemBlocking(level, source, 4) == 0, "Sword bypasses shield from behind");

            attacker.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_HOE));
            config.setEnabled("scythe", false);
            defender.setYHeadRot(0);
            test.assertTrue(defender.applyItemBlocking(level, source, 4) == 4, "Disabled scythe blocks normally");
            config.setEnabled("scythe", true);
            var arrow = EntityType.ARROW.create(level, EntitySpawnReason.COMMAND);
            test.assertTrue(arrow != null, "Arrow can be created");
            arrow.setPos(attacker.position());
            var arrowSource = level.damageSources().arrow(arrow, attacker);
            test.assertTrue(defender.applyItemBlocking(level, arrowSource, 4) == 4,
                    "Arrow remains blockable in front even when shooter holds scythe");
            defender.stopUsingItem();
            test.assertTrue(defender.applyItemBlocking(level, source, 4) == 0, "Lowered shield cannot block");
        } finally {
            defender.discard();
            config.setEnabled("scythe", enabled);
        }
        test.succeed();
    }
}

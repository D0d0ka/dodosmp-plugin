package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

public final class OptimizationTests {
    @GameTest
    public void denseXpConservesEveryOrbCount(GameTestHelper test) {
        try (var fixture = new Fixture(test)) {
            for (int i = 0; i < 80; i++) fixture.orb(7, 0);
            fixture.orbs.getFirst().tick();
            test.assertTrue(fixture.orbs.stream().filter(orb -> !orb.isRemoved()).count() == 1,
                    "80 nearby equal-value orbs become one entity across all 40 vanilla groups");
            test.assertTrue(fixture.totalXp() == 560, "All 560 XP remain after merging");
            test.assertTrue(fixture.saved(fixture.orbs.getFirst()).getIntOr("Count", 0) == 80,
                    "Stack retains 80 individual vanilla pickups, rather than one larger XP value");
        }
        test.succeed();
    }

    @GameTest
    public void radiusValuesAndSpecialOrbsStaySeparate(GameTestHelper test) {
        try (var fixture = new Fixture(test)) {
            var first = fixture.orb(7, 0);
            fixture.orb(3, 0);
            fixture.orb(7, 2);
            fixture.orb(7, 0).setCustomName(Component.literal("Keep me"));
            fixture.orb(7, 0).addTag("custom_orb");
            var damaged = fixture.orb(7, 0);
            damaged.hurtServer(test.getLevel(), test.getLevel().damageSources().generic(), 1);
            first.tick();
            test.assertTrue(fixture.orbs.stream().noneMatch(ExperienceOrb::isRemoved),
                    "Different values, distant, named, tagged and differently damaged orbs do not merge");
        }
        test.succeed();
    }

    @GameTest
    public void liveTogglesRestoreVanillaGroups(GameTestHelper test) {
        try (var fixture = new Fixture(test)) {
            var first = fixture.orb(7, 0);
            var second = fixture.orb(7, 0);
            test.assertTrue((first.getId() - second.getId()) % 40 != 0, "Pair belongs to different vanilla groups");
            DodoConfig.getInstance().setEnabled(OptimizationFeature.ID, false);
            first.tick();
            test.assertFalse(second.isRemoved(), "Disabled module retains vanilla grouping");
            DodoConfig.getInstance().setEnabled(OptimizationFeature.ID, true);
            DodoConfig.getInstance().setSetting(OptimizationFeature.DISABLE_XP_MERGE, true);
            first.tickCount = 21;
            first.tick();
            test.assertFalse(second.isRemoved(), "Individual setting also retains vanilla grouping");
            DodoConfig.getInstance().setSetting(OptimizationFeature.DISABLE_XP_MERGE, false);
            first.tickCount = 41;
            first.tick();
            test.assertTrue(second.isRemoved() && fixture.totalXp() == 14, "Re-enabling takes effect on next vanilla scan");
        }
        test.succeed();
    }

    @GameTest
    public void stackBoundAndVanillaAgeSurviveCandidateSnapshot(GameTestHelper test) {
        try (var fixture = new Fixture(test)) {
            var first = fixture.orb(7, 0);
            var data = fixture.saved(first);
            data.putInt("Count", OptimizationFeature.MAX_XP_STACK - 1);
            data.putShort("Age", (short) 100);
            first.load(TagValueInput.create(ProblemReporter.DISCARDING, test.getLevel().registryAccess(), data));
            fixture.orb(7, 0);
            fixture.orb(7, 0);
            first.tick();
            test.assertTrue(fixture.saved(first).getIntOr("Count", 0) == OptimizationFeature.MAX_XP_STACK,
                    "Preselected candidates cannot push a stack past the bound");
            test.assertTrue(fixture.orbs.stream().filter(orb -> !orb.isRemoved()).count() == 2,
                    "Excess orb stays alive rather than losing XP");
            test.assertTrue(fixture.totalXp() == (OptimizationFeature.MAX_XP_STACK + 1L) * 7,
                    "Stack limit preserves total XP");
            test.assertTrue(fixture.saved(first).getIntOr("Age", -1) == 1,
                    "Vanilla merge keeps the youngest age and then advances one tick");
        }
        test.succeed();
    }

    @GameTest
    public void saveLoadPickupCooldownAndMendingStayVanilla(GameTestHelper test) {
        try (var fixture = new Fixture(test)) {
            var first = fixture.orb(7, 0);
            fixture.orb(7, 0);
            fixture.orb(7, 0);
            first.tick();
            var data = fixture.saved(first);
            test.assertTrue(data.getIntOr("Count", 0) == 3
                    && fixture.orbs.stream().filter(orb -> !orb.isRemoved()).count() == 1,
                    "Three orbs actually merged before persistence and pickup checks");
            first.discard();
            var restored = (ExperienceOrb) EntityType.loadEntityRecursive(data, test.getLevel(),
                    EntitySpawnReason.LOAD, entity -> entity);
            test.assertTrue(restored != null, "Stack reloads through vanilla entity NBT");
            fixture.orbs.add(restored);
            test.getLevel().addFreshEntity(restored);
            test.assertTrue(fixture.totalXp() == 21, "Save/load retains every XP point");
            DodoConfig.getInstance().setEnabled(OptimizationFeature.ID, false);
            var player = test.makeMockServerPlayerInLevel();
            try {
                var sword = new ItemStack(Items.DIAMOND_SWORD);
                sword.enchant(test.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(Enchantments.MENDING), 1);
                sword.setDamageValue(100);
                player.setItemSlot(EquipmentSlot.MAINHAND, sword);
                player.takeXpDelay = 0;
                restored.playerTouch(player);
                test.assertTrue(sword.getDamageValue() == 86 && player.takeXpDelay == 2,
                        "One pickup repairs exactly 14 durability and starts vanilla cooldown");
                restored.playerTouch(player);
                test.assertTrue(sword.getDamageValue() == 86, "Repeated touch cannot bypass cooldown");
                for (int i = 0; i < 2; i++) {
                    player.takeXpDelay = 0;
                    restored.playerTouch(player);
                }
                test.assertTrue(sword.getDamageValue() == 58 && restored.isRemoved(),
                        "Three original pickups repair 42 durability, even after disabling");
                test.assertTrue(player.totalExperience == 0, "XP used for Mending is not also granted to player");
            } finally {
                player.discard();
            }
        }
        test.succeed();
    }

    private static final class Fixture implements AutoCloseable {
        final GameTestHelper test;
        final List<ExperienceOrb> orbs = new ArrayList<>();
        final DodoConfig config = DodoConfig.getInstance();
        final boolean enabled = config.isEnabled(OptimizationFeature.ID);
        final boolean disabledXp = config.getSetting(OptimizationFeature.DISABLE_XP_MERGE, false);

        Fixture(GameTestHelper test) {
            this.test = test;
            config.setEnabled(OptimizationFeature.ID, true);
            config.setSetting(OptimizationFeature.DISABLE_XP_MERGE, false);
        }

        ExperienceOrb orb(int value, double offset) {
            var pos = Vec3.atCenterOf(test.absolutePos(new BlockPos(1, 3, 1))).add(offset, 0, 0);
            var orb = new ExperienceOrb(test.getLevel(), pos.x, pos.y, pos.z, value);
            // ServerLevel increments tickCount before calling Entity.tick().
            orb.tickCount = 1;
            orb.setNoGravity(true);
            orb.setDeltaMovement(Vec3.ZERO);
            test.getLevel().addFreshEntity(orb);
            orbs.add(orb);
            return orb;
        }

        CompoundTag saved(ExperienceOrb orb) {
            var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, test.getLevel().registryAccess());
            orb.save(output);
            return output.buildResult();
        }

        long totalXp() {
            return orbs.stream().filter(orb -> !orb.isRemoved())
                    .mapToLong(orb -> (long) orb.getValue() * saved(orb).getIntOr("Count", 0)).sum();
        }

        @Override public void close() {
            orbs.forEach(ExperienceOrb::discard);
            config.setEnabled(OptimizationFeature.ID, enabled);
            config.setSetting(OptimizationFeature.DISABLE_XP_MERGE, disabledXp);
        }
    }
}

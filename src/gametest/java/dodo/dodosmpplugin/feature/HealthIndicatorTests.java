package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.ChatFormatting;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;

public final class HealthIndicatorTests {
    @GameTest
    public void absorptionUpdatesAndIndicatorLifecycle(GameTestHelper test) throws Exception {
        var config = DodoConfig.getInstance();
        boolean enabled = config.isEnabled(HealthIndicatorFeature.ID);
        var level = test.getLevel();
        var server = level.getServer();
        var owner = EntityType.COW.create(level, EntitySpawnReason.COMMAND);
        test.assertTrue(owner != null, "Test cow can be created");
        owner.setNoAi(true);
        var position = test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
        owner.setPos(position.getX() + 0.5, position.getY(), position.getZ() + 0.5);
        level.addFreshEntity(owner);
        try {
            config.setEnabled(HealthIndicatorFeature.ID, true);
            HealthIndicatorFeature.updateIndicators(server);
            var display = indicator(test, owner);
            test.assertTrue(display != null, "Living owner has an indicator");
            test.assertFalse(display.shouldBeSaved(), "Runtime indicator is never saved");
            assertText(test, display, "♥ 10 / 10", ChatFormatting.GREEN);

            // Health stays constant: effect and absorption changes must invalidate the cache.
            owner.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 200, 0));
            HealthIndicatorFeature.updateIndicators(server);
            assertText(test, display, "♥ 10 / 10 + 4 ♥", ChatFormatting.YELLOW);
            owner.setAbsorptionAmount(1.5F);
            HealthIndicatorFeature.updateIndicators(server);
            assertText(test, display, "♥ 10 / 10 + 1.5 ♥", ChatFormatting.YELLOW);
            owner.setAbsorptionAmount(0);
            HealthIndicatorFeature.updateIndicators(server);
            assertText(test, display, "♥ 10 / 10", ChatFormatting.YELLOW);
            owner.removeEffect(MobEffects.ABSORPTION);
            HealthIndicatorFeature.updateIndicators(server);
            assertText(test, display, "♥ 10 / 10", ChatFormatting.GREEN);

            owner.setHealth(5);
            HealthIndicatorFeature.updateIndicators(server);
            assertText(test, display, "♥ 5 / 10", ChatFormatting.YELLOW);
            owner.setHealth(2.5F);
            HealthIndicatorFeature.updateIndicators(server);
            assertText(test, display, "♥ 2.5 / 10", ChatFormatting.RED);

            owner.setInvisible(true);
            HealthIndicatorFeature.updateIndicators(server);
            test.assertTrue(display.isRemoved() && HealthIndicatorFeature.ownerOf(display) == null,
                    "Invisible owners leave no visible indicator or stale ownership");
            owner.setInvisible(false);
            HealthIndicatorFeature.updateIndicators(server);
            display = indicator(test, owner);
            test.assertTrue(display != null, "Indicator returns after invisibility ends");
            owner.discard();
            HealthIndicatorFeature.updateIndicators(server);
            test.assertTrue(display.isRemoved(), "Removed owners leave no orphan indicator");
        } finally {
            owner.discard();
            config.setEnabled(HealthIndicatorFeature.ID, false);
            HealthIndicatorFeature.updateIndicators(server);
            config.setEnabled(HealthIndicatorFeature.ID, enabled);
        }
        test.succeed();
    }

    private static Display.TextDisplay indicator(GameTestHelper test, LivingEntity owner) {
        for (Entity entity : test.getLevel().getAllEntities()) {
            if (entity instanceof Display.TextDisplay display && HealthIndicatorFeature.ownerOf(entity) == owner) {
                return display;
            }
        }
        return null;
    }

    private static void assertText(GameTestHelper test, Display.TextDisplay display,
                                   String expected, ChatFormatting color) throws Exception {
        var getter = Display.TextDisplay.class.getDeclaredMethod("getText");
        getter.setAccessible(true);
        Component text = (Component) getter.invoke(display);
        test.assertTrue(text.getString().equals(expected), "Expected indicator text: " + expected + ", got: " + text.getString());
        test.assertTrue(text.getStyle().getColor() != null
                && text.getStyle().getColor().getValue() == color.getColor(), "Expected indicator color: " + color);
    }
}

package dodo.dodosmpplugin.feature;

import com.mojang.math.Transformation;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.mixin.HealthIndicatorDisplayAccessor;
import dodo.dodosmpplugin.mixin.HealthIndicatorTextDisplayAccessor;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public final class HealthIndicatorFeature implements DodoFeature {
    public static final String ID = "health_indicator";
    private static final double NAME_OFFSET = 0.65;
    private static final Map<LivingEntity, RuntimeHealthDisplay> INDICATORS = new IdentityHashMap<>();
    private static final Map<RuntimeHealthDisplay, LivingEntity> OWNERS = new IdentityHashMap<>();

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public void register() {
        ServerTickEvents.END_SERVER_TICK.register(HealthIndicatorFeature::updateIndicators);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> clearIndicators());
    }

    static Component healthText(LivingEntity entity) {
        float health = Math.max(0.0F, entity.getHealth());
        float maximum = Math.max(1.0F, entity.getMaxHealth());
        float ratio = health / maximum;
        ChatFormatting color = ratio > 0.5F
                ? ChatFormatting.GREEN
                : ratio > 0.25F ? ChatFormatting.YELLOW : ChatFormatting.RED;
        return Component.literal("\u2665 " + format(health) + " / " + format(maximum)).withStyle(color);
    }

    static void updateIndicators(MinecraftServer server) {
        if (!DodoConfig.getInstance().isEnabled(ID)) {
            clearIndicators();
            return;
        }

        for (ServerLevel level : server.getAllLevels()) {
            List<LivingEntity> livingEntities = new ArrayList<>();
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof LivingEntity living && living.isAlive() && !living.isRemoved()) {
                    livingEntities.add(living);
                }
            }
            livingEntities.forEach(HealthIndicatorFeature::update);
        }

        var iterator = INDICATORS.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            LivingEntity owner = entry.getKey();
            RuntimeHealthDisplay display = entry.getValue();
            if (owner.isRemoved() || !owner.isAlive() || display.isRemoved()
                    || owner.level() != display.level()) {
                display.discard();
                OWNERS.remove(display);
                iterator.remove();
            }
        }
    }

    public static LivingEntity ownerOf(Entity entity) {
        return entity instanceof RuntimeHealthDisplay display ? OWNERS.get(display) : null;
    }

    private static void update(LivingEntity owner) {
        RuntimeHealthDisplay display = INDICATORS.get(owner);
        if (display == null || display.isRemoved() || display.level() != owner.level()) {
            if (display != null) {
                display.discard();
                OWNERS.remove(display);
            }
            display = new RuntimeHealthDisplay((ServerLevel) owner.level());
            display.configure();
            display.update(owner);
            if (!((ServerLevel) owner.level()).addFreshEntity(display)) {
                display.discard();
                INDICATORS.remove(owner);
                return;
            }
            INDICATORS.put(owner, display);
            OWNERS.put(display, owner);
            return;
        }
        display.update(owner);
    }

    private static void clearIndicators() {
        for (RuntimeHealthDisplay display : INDICATORS.values()) {
            display.discard();
        }
        INDICATORS.clear();
        OWNERS.clear();
    }

    private static String format(float value) {
        int tenths = Math.round(Math.max(0.0F, value) * 10.0F);
        return tenths % 10 == 0
                ? Integer.toString(tenths / 10)
                : tenths / 10 + "." + tenths % 10;
    }

    private static final class RuntimeHealthDisplay extends Display.TextDisplay {
        private float lastHealth = Float.NaN;
        private float lastMaximum = Float.NaN;

        private RuntimeHealthDisplay(ServerLevel level) {
            super(EntityType.TEXT_DISPLAY, level);
        }

        private void configure() {
            HealthIndicatorDisplayAccessor display = (HealthIndicatorDisplayAccessor) (Object) this;
            display.dodo$setBillboardConstraints(Display.BillboardConstraints.CENTER);
            display.dodo$setTransformation(new Transformation(
                    new Vector3f(),
                    new Quaternionf(),
                    new Vector3f(0.8F, 0.8F, 0.8F),
                    new Quaternionf()
            ));
            display.dodo$setPosRotInterpolationDuration(1);

            HealthIndicatorTextDisplayAccessor text = (HealthIndicatorTextDisplayAccessor) (Object) this;
            text.dodo$setLineWidth(200);
            text.dodo$setTextOpacity((byte) -1);
            text.dodo$setBackgroundColor(0);
            text.dodo$setFlags(Display.TextDisplay.FLAG_SHADOW);
        }

        private void update(LivingEntity owner) {
            setPos(owner.getX(), owner.getY() + owner.getBbHeight() + NAME_OFFSET, owner.getZ());
            float health = owner.getHealth();
            float maximum = owner.getMaxHealth();
            if (Float.compare(lastHealth, health) != 0 || Float.compare(lastMaximum, maximum) != 0) {
                ((HealthIndicatorTextDisplayAccessor) (Object) this).dodo$setText(healthText(owner));
                lastHealth = health;
                lastMaximum = maximum;
            }
        }

        @Override
        public boolean shouldBeSaved() {
            return false;
        }
    }
}

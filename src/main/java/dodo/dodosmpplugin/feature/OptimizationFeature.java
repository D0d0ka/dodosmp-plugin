package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Conservative entity optimizations; never reduce world simulation tick rates. */
public final class OptimizationFeature implements DodoFeature {
    public static final String ID = "optimization";
    public static final String SETTING_PREFIX = "optimization_";
    public static final String DISABLE_XP_MERGE = "optimization_disable_xp_merge";
    public static final String DISABLE_HEALTH_INDEX = "optimization_disable_health_index";
    public static final String DISABLE_BREWING_REUSE = "optimization_disable_brewing_reuse";
    public static final String DISABLE_HOPPER_BOX_CACHE = "optimization_disable_hopper_box_cache";
    public static final String DISABLE_GOAL_FLAG_CHECKS = "optimization_disable_goal_flag_checks";
    public static final String DISABLE_MOVEMENT_BLOCKPOS_CACHE = "optimization_disable_movement_blockpos_cache";
    public static final int MAX_XP_STACK = 1024;
    private static final Map<ServerLevel, Set<LivingEntity>> LIVING_ENTITIES = new IdentityHashMap<>();

    @Override public String getId() { return ID; }

    @Override public void register() {
        // Maintain the index even while disabled: toggling on needs no rescan and
        // never misses entities that loaded while the optimization was off.
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof LivingEntity living) {
                LIVING_ENTITIES.computeIfAbsent(level, key -> new LinkedHashSet<>()).add(living);
            }
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            var living = LIVING_ENTITIES.get(level);
            if (living != null && entity instanceof LivingEntity) living.remove(entity);
        });
        ServerWorldEvents.UNLOAD.register((server, level) -> LIVING_ENTITIES.remove(level));
        ServerLifecycleEvents.SERVER_STARTING.register(server -> LIVING_ENTITIES.clear());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> LIVING_ENTITIES.clear());
    }

    public static boolean mergeXp() {
        return enabled(DISABLE_XP_MERGE);
    }

    public static boolean reuseBrewingBits() {
        return enabled(DISABLE_BREWING_REUSE);
    }

    public static boolean cacheHopperBox() {
        return enabled(DISABLE_HOPPER_BOX_CACHE);
    }

    public static boolean optimizeGoalFlags() {
        return enabled(DISABLE_GOAL_FLAG_CHECKS);
    }

    public static boolean cacheMovementBlockPos() {
        return enabled(DISABLE_MOVEMENT_BLOCKPOS_CACHE);
    }

    /** A snapshot because creating a health display adds an entity to the world. */
    public static List<LivingEntity> healthIndicatorCandidates(ServerLevel level) {
        if (enabled(DISABLE_HEALTH_INDEX)) {
            var living = LIVING_ENTITIES.get(level);
            return living == null ? List.of() : new ArrayList<>(living);
        }
        var living = new ArrayList<LivingEntity>();
        for (var entity : level.getAllEntities()) {
            if (entity instanceof LivingEntity candidate) living.add(candidate);
        }
        return living;
    }

    private static boolean enabled(String disabledSetting) {
        var config = DodoConfig.getInstance();
        return config.isEnabled(ID) && !config.getSetting(disabledSetting, false);
    }
}

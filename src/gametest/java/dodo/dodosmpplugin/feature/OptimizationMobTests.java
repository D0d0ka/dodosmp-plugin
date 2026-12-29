package dodo.dodosmpplugin.feature;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodosmpPlugin;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.level.block.Blocks;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class OptimizationMobTests {
    @GameTest
    public void groupedSettingsPersistSuggestValidateAndKeepLegacyAliases(GameTestHelper test) throws Exception {
        try (var scope = new Scope()) {
            var server = test.getLevel().getServer();
            var dispatcher = server.getCommands().getDispatcher();
            var messages = new ArrayList<String>();
            var source = server.createCommandSourceStack().withSource(new CommandSource() {
                @Override public void sendSystemMessage(Component text) { messages.add(text.getString()); }
                @Override public boolean acceptsSuccess() { return true; }
                @Override public boolean acceptsFailure() { return true; }
                @Override public boolean shouldInformAdmins() { return false; }
            });
            try {
                test.assertTrue(dispatcher.execute("dodosmpplugin settings set optimization disable_xp_merge true", source) == 1,
                        "Requested short grouped command executes");
                test.assertTrue(scope.config.getSetting(OptimizationFeature.DISABLE_XP_MERGE, false), "Existing config key is updated");
                var saved = com.google.gson.JsonParser.parseString(Files.readString(FabricLoader.getInstance()
                        .getConfigDir().resolve("dodosmp.json"))).getAsJsonObject().getAsJsonObject("settings");
                test.assertTrue(saved.get("optimization_disable_xp_merge").getAsBoolean()
                                && !saved.has("disable_xp_merge"), "Persistence retains the existing JSON format");
                var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse(
                        "dodosmpplugin settings set optimization ", source)).get().getList();
                for (String key : scope.settings.keySet()) {
                    String shortKey = key.substring(OptimizationFeature.SETTING_PREFIX.length());
                    test.assertTrue(suggestions.stream().anyMatch(s -> s.getText().equals(shortKey)), "Autocomplete includes " + shortKey);
                }
                test.assertTrue(suggestions.stream().allMatch(s -> s.getText().startsWith("disable_")
                                && !s.getText().startsWith("optimization_")), "Autocomplete uses short keys from this group only");
                var before = new LinkedHashMap<>(scope.config.getSettings());
                test.assertTrue(dispatcher.execute("dodosmpplugin settings set optimization auto_reload true", source) == 0
                                && dispatcher.execute("dodosmpplugin settings set optimization disable_missing true", source) == 0
                                && before.equals(scope.config.getSettings()), "Unknown and unrelated keys are rejected without mutation");
                messages.clear();
                test.assertTrue(dispatcher.execute("dodosmpplugin settings list optimization", source) == 1,
                        "Optimization-only settings list is available");
                String listing = String.join("\n", messages);
                test.assertTrue(listing.contains("optimization disable_xp_merge = true")
                                && listing.contains("optimization disable_goal_flag_checks = false")
                                && !listing.contains("anticheat") && !listing.contains("Rules:"), "Grouped list uses new syntax and excludes unrelated settings");
                test.assertTrue(dispatcher.execute("dodosmpplugin settings set optimization_disable_xp_merge false", source) == 1
                                && !scope.config.getSetting(OptimizationFeature.DISABLE_XP_MERGE, true), "Legacy flat alias remains compatible");
                boolean denied = false;
                try {
                    dispatcher.execute("dodosmpplugin settings set optimization disable_xp_merge true",
                            source.withPermission(PermissionSet.NO_PERMISSIONS));
                } catch (CommandSyntaxException expected) { denied = true; }
                test.assertTrue(denied && !scope.config.getSetting(OptimizationFeature.DISABLE_XP_MERGE, false),
                        "Grouped command preserves operator permission requirement");
            } finally {
                scope.restore();
                scope.config.save();
            }
        }
        test.succeed();
    }

    @GameTest
    public void goalDecisionsAndCallbackOrderMatchVanillaWithLiveChanges(GameTestHelper test) {
        try (var scope = new Scope()) {
            var vanilla = goalTrace(scope.config, 0);
            var optimized = goalTrace(scope.config, 1);
            var toggled = goalTrace(scope.config, 2);
            test.assertTrue(vanilla.equals(optimized), "All goal callbacks and decisions match vanilla through flag, priority and goal changes");
            test.assertTrue(vanilla.equals(toggled), "Live optimization toggles preserve running goal state and callback order");
        }
        test.succeed();
    }

    @GameTest
    public void everyGoalFlagCombinationKeepsVanillaEligibility(GameTestHelper test) {
        try (var scope = new Scope()) {
            var flags = Goal.Flag.values();
            for (int mask = 0; mask < 1 << flags.length; mask++) {
                for (int disabled = 0; disabled < 1 << flags.length; disabled++) {
                    var selector = new GoalSelector();
                    var goal = new Goal() { @Override public boolean canUse() { return true; } };
                    var used = EnumSet.noneOf(Goal.Flag.class);
                    for (int bit = 0; bit < flags.length; bit++) {
                        if ((mask & 1 << bit) != 0) used.add(flags[bit]);
                        if ((disabled & 1 << bit) != 0) selector.disableControlFlag(flags[bit]);
                    }
                    goal.setFlags(used);
                    selector.addGoal(0, goal);
                    selector.tick();
                    test.assertTrue(selector.getAvailableGoals().iterator().next().isRunning() == ((mask & disabled) == 0),
                            "Goal eligibility matches for flags " + mask + " and disabled flags " + disabled);
                }
            }
        }
        test.succeed();
    }

    @GameTest
    public void movementCoordinatesMatchVanillaAcrossSupportShapesAndBoundaries(GameTestHelper test) throws Exception {
        try (var scope = new Scope()) {
            var level = test.getLevel();
            var cow = EntityType.COW.create(level, EntitySpawnReason.COMMAND);
            var onPos = Entity.class.getDeclaredMethod("getOnPos", float.class);
            onPos.setAccessible(true);
            var jumpFactor = Entity.class.getDeclaredMethod("getBlockJumpFactor");
            jumpFactor.setAccessible(true);
            var support = test.absolutePos(new BlockPos(2, 2, 2));
            var oldState = level.getBlockState(support);
            try {
                for (var block : List.of(Blocks.STONE, Blocks.ICE, Blocks.HONEY_BLOCK, Blocks.OAK_FENCE,
                        Blocks.COBBLESTONE_WALL, Blocks.OAK_FENCE_GATE)) {
                    level.setBlockAndUpdate(support, block.defaultBlockState());
                    for (boolean supported : new boolean[] {false, true}) {
                        cow.mainSupportingBlockPos = supported ? Optional.of(support) : Optional.empty();
                        for (double dx : new double[] {-0.001, 0, 0.999, 1.001}) {
                            for (double dy : new double[] {1, 1.5, 1.999, 2}) {
                                cow.setPos(support.getX() + dx, support.getY() + dy, support.getZ() - 0.001);
                                // setPos can update other state: supply the intended current support after it.
                                cow.mainSupportingBlockPos = supported ? Optional.of(support) : Optional.empty();
                                for (float offset : new float[] {0, 0.00001F, 0.2F, 0.500001F, 0.999999F}) {
                                    scope.config.setSetting(OptimizationFeature.DISABLE_MOVEMENT_BLOCKPOS_CACHE, true);
                                    var vanilla = (BlockPos) onPos.invoke(cow, offset);
                                    Object vanillaJump = jumpFactor.invoke(cow);
                                    scope.config.setSetting(OptimizationFeature.DISABLE_MOVEMENT_BLOCKPOS_CACHE, false);
                                    test.assertTrue(vanilla.equals(onPos.invoke(cow, offset))
                                                    && vanillaJump.equals(jumpFactor.invoke(cow)),
                                            "Supporting blocks, offset rounding and fresh jump properties match vanilla");
                                }
                            }
                        }
                    }
                }
                cow.mainSupportingBlockPos = Optional.empty();
                for (var pos : List.of(new net.minecraft.world.phys.Vec3(-0.001, -1.001, -0.999),
                        new net.minecraft.world.phys.Vec3(0, 0, 0), new net.minecraft.world.phys.Vec3(-1, -2, -3))) {
                    cow.setPos(pos);
                    scope.config.setSetting(OptimizationFeature.DISABLE_MOVEMENT_BLOCKPOS_CACHE, true);
                    BlockPos vanilla = cow.getBlockPosBelowThatAffectsMyMovement();
                    scope.config.setSetting(OptimizationFeature.DISABLE_MOVEMENT_BLOCKPOS_CACHE, false);
                    BlockPos cached = cow.getBlockPosBelowThatAffectsMyMovement();
                    test.assertTrue(vanilla.equals(cached) && cached == cow.getBlockPosBelowThatAffectsMyMovement(),
                            "Negative boundary coordinates stay exact and repeated queries reuse their immutable BlockPos");
                }
                scope.config.setEnabled(OptimizationFeature.ID, false);
                test.assertTrue(cow.getBlockPosBelowThatAffectsMyMovement() != cow.getBlockPosBelowThatAffectsMyMovement(),
                        "Master disable immediately restores vanilla allocation");
            } finally {
                cow.discard();
                level.setBlockAndUpdate(support, oldState);
            }
        }
        test.succeed();
    }

    @GameTest
    public void mobMovementAllocatesLessAndGoalFastPathDoesNotAddAllocations(GameTestHelper test) {
        var bean = java.lang.management.ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean allocations)
                || !allocations.isThreadAllocatedMemorySupported() || !allocations.isThreadAllocatedMemoryEnabled()) {
            test.succeed();
            return;
        }
        try (var scope = new Scope()) {
            var selector = new GoalSelector();
            for (int i = 0; i < 64; i++) {
                var goal = new Goal() { @Override public boolean canUse() { return false; } };
                goal.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
                selector.addGoal(i, goal);
            }
            var cow = EntityType.COW.create(test.getLevel(), EntitySpawnReason.COMMAND);
            cow.setPos(net.minecraft.world.phys.Vec3.atCenterOf(test.absolutePos(new BlockPos(1, 3, 1))));
            cow.mainSupportingBlockPos = Optional.empty();
            Runnable goals = selector::tick;
            Runnable movement = () -> cow.getBlockPosBelowThatAffectsMyMovement();
            try {
                for (boolean disabled : new boolean[] {true, false}) {
                    scope.config.setSetting(OptimizationFeature.DISABLE_GOAL_FLAG_CHECKS, disabled);
                    scope.config.setSetting(OptimizationFeature.DISABLE_MOVEMENT_BLOCKPOS_CACHE, disabled);
                    for (int i = 0; i < 5000; i++) { goals.run(); movement.run(); }
                }
                scope.config.setSetting(OptimizationFeature.DISABLE_GOAL_FLAG_CHECKS, true);
                long oldGoals = allocatedBytes(allocations, goals);
                scope.config.setSetting(OptimizationFeature.DISABLE_GOAL_FLAG_CHECKS, false);
                long newGoals = allocatedBytes(allocations, goals);
                scope.config.setSetting(OptimizationFeature.DISABLE_MOVEMENT_BLOCKPOS_CACHE, true);
                long oldMovement = allocatedBytes(allocations, movement);
                scope.config.setSetting(OptimizationFeature.DISABLE_MOVEMENT_BLOCKPOS_CACHE, false);
                long newMovement = allocatedBytes(allocations, movement);
                DodosmpPlugin.LOGGER.info("[DodoSMP] Mob optimization allocations / 5000 calls: 64-goal selector {} -> {} bytes, movement position {} -> {} bytes",
                        oldGoals, newGoals, oldMovement, newMovement);
                test.assertTrue(newGoals <= oldGoals, "Empty-flag fast path adds no server-thread allocations");
                test.assertTrue(newMovement < oldMovement, "Repeated movement queries reduce actual server-thread allocations");
            } finally {
                cow.discard();
            }
        }
        test.succeed();
    }

    private static long allocatedBytes(com.sun.management.ThreadMXBean allocations, Runnable action) {
        long id = Thread.currentThread().threadId();
        long before = allocations.getThreadAllocatedBytes(id);
        for (int i = 0; i < 5000; i++) action.run();
        return allocations.getThreadAllocatedBytes(id) - before;
    }

    private static List<String> goalTrace(DodoConfig config, int mode) {
        var trace = new ArrayList<String>();
        var selector = new GoalSelector();
        int[] step = {0};
        var goals = new ArrayList<TraceGoal>();
        for (int id = 0; id < 8; id++) {
            var goal = new TraceGoal(id, step, trace);
            var flags = switch (id) {
                case 0, 7 -> EnumSet.of(Goal.Flag.MOVE);
                case 1 -> EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK);
                case 2 -> EnumSet.of(Goal.Flag.LOOK);
                case 3 -> EnumSet.of(Goal.Flag.JUMP);
                case 4 -> EnumSet.of(Goal.Flag.TARGET);
                case 5 -> EnumSet.noneOf(Goal.Flag.class);
                default -> EnumSet.allOf(Goal.Flag.class);
            };
            goal.setFlags(flags);
            goals.add(goal);
            selector.addGoal(id == 3 ? 0 : id == 7 ? 1 : id + 1, goal);
        }
        for (; step[0] < 30; step[0]++) {
            int tick = step[0];
            config.setSetting(OptimizationFeature.DISABLE_GOAL_FLAG_CHECKS, mode == 0 || mode == 2 && tick % 3 == 0);
            if (tick == 5) selector.disableControlFlag(Goal.Flag.MOVE);
            if (tick == 7) selector.enableControlFlag(Goal.Flag.MOVE);
            if (tick == 9) selector.disableControlFlag(Goal.Flag.JUMP);
            if (tick == 11) selector.enableControlFlag(Goal.Flag.JUMP);
            if (tick == 12) goals.get(4).setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
            if (tick == 13) selector.removeGoal(goals.get(1));
            if (tick == 16) selector.addGoal(0, goals.get(1));
            selector.tick();
            selector.tickRunningGoals(false);
            for (var wrapped : selector.getAvailableGoals()) {
                trace.add(tick + ":running:" + ((TraceGoal) wrapped.getGoal()).id + ":" + wrapped.isRunning());
            }
        }
        return trace;
    }

    private static final class TraceGoal extends Goal {
        final int id;
        final int[] step;
        final List<String> trace;
        TraceGoal(int id, int[] step, List<String> trace) { this.id = id; this.step = step; this.trace = trace; }
        private void record(String event) { trace.add(step[0] + ":" + id + ":" + event); }
        @Override public EnumSet<Flag> getFlags() { record("flags"); return super.getFlags(); }
        @Override public boolean canUse() { record("use"); return (step[0] + id) % 4 != 0; }
        @Override public boolean canContinueToUse() { record("continue"); return (step[0] + id) % 5 != 0; }
        @Override public boolean isInterruptable() { record("interruptable"); return id != 3; }
        @Override public boolean requiresUpdateEveryTick() { record("everyTick"); return id % 2 == 0; }
        @Override public void start() { record("start"); }
        @Override public void stop() { record("stop"); }
        @Override public void tick() { record("tick"); }
    }

    private static final class Scope implements AutoCloseable {
        final DodoConfig config = DodoConfig.getInstance();
        final boolean enabled = config.isEnabled(OptimizationFeature.ID);
        final Map<String, Boolean> settings = new LinkedHashMap<>();
        Scope() {
            config.setEnabled(OptimizationFeature.ID, true);
            for (String key : List.of(OptimizationFeature.DISABLE_XP_MERGE, OptimizationFeature.DISABLE_HEALTH_INDEX,
                    OptimizationFeature.DISABLE_BREWING_REUSE, OptimizationFeature.DISABLE_HOPPER_BOX_CACHE,
                    OptimizationFeature.DISABLE_GOAL_FLAG_CHECKS, OptimizationFeature.DISABLE_MOVEMENT_BLOCKPOS_CACHE)) {
                settings.put(key, config.getSetting(key, false));
                config.setSetting(key, false);
            }
        }
        void restore() {
            config.setEnabled(OptimizationFeature.ID, enabled);
            settings.forEach(config::setSetting);
        }
        @Override public void close() { restore(); }
    }
}

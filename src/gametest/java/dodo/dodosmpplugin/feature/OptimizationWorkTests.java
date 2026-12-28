package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodosmpPlugin;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BrewingStandBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class OptimizationWorkTests {
    @GameTest
    public void unchangedBrewingAndHopperQueriesAllocateLess(GameTestHelper test) {
        var bean = java.lang.management.ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean allocations)
                || !allocations.isThreadAllocatedMemorySupported() || !allocations.isThreadAllocatedMemoryEnabled()) {
            test.succeed();
            return;
        }
        try (var scope = new Scope()) {
            var level = test.getLevel();
            var standPos = test.absolutePos(new BlockPos(1, 2, 1));
            var hopperPos = test.absolutePos(new BlockPos(4, 2, 1));
            level.setBlockAndUpdate(standPos, Blocks.BREWING_STAND.defaultBlockState());
            level.setBlockAndUpdate(hopperPos, Blocks.HOPPER.defaultBlockState());
            var stand = (BrewingStandBlockEntity) level.getBlockEntity(standPos);
            var hopper = (HopperBlockEntity) level.getBlockEntity(hopperPos);
            Runnable brew = () -> BrewingStandBlockEntity.serverTick(level, standPos, stand.getBlockState(), stand);
            Runnable query = () -> HopperBlockEntity.getItemsAtAndAbove(level, hopper);
            try {
                // Warm both paths before measuring actual server-thread allocations;
                // no wall-clock/TPS assertions dependent on machine speed.
                for (boolean disabled : new boolean[] {true, false}) {
                    scope.config.setSetting(OptimizationFeature.DISABLE_BREWING_REUSE, disabled);
                    scope.config.setSetting(OptimizationFeature.DISABLE_HOPPER_BOX_CACHE, disabled);
                    for (int i = 0; i < 20000; i++) { brew.run(); query.run(); }
                }
                scope.config.setSetting(OptimizationFeature.DISABLE_BREWING_REUSE, true);
                long brewBaseline = allocatedBytes(allocations, brew);
                scope.config.setSetting(OptimizationFeature.DISABLE_BREWING_REUSE, false);
                long brewOptimized = allocatedBytes(allocations, brew);
                scope.config.setSetting(OptimizationFeature.DISABLE_HOPPER_BOX_CACHE, true);
                long hopperBaseline = allocatedBytes(allocations, query);
                scope.config.setSetting(OptimizationFeature.DISABLE_HOPPER_BOX_CACHE, false);
                long hopperOptimized = allocatedBytes(allocations, query);
                DodosmpPlugin.LOGGER.info("[DodoSMP] Optimization allocations / 20000 calls: brewing {} -> {} bytes, hopper query {} -> {} bytes",
                        brewBaseline, brewOptimized, hopperBaseline, hopperOptimized);
                test.assertTrue(brewOptimized < brewBaseline, "Unchanged brewing actually allocates less memory");
                test.assertTrue(hopperOptimized < hopperBaseline, "Hopper geometry reuse actually allocates less memory");
            } finally {
                level.removeBlock(standPos, false);
                level.removeBlock(hopperPos, false);
            }
        }
        test.succeed();
    }

    private static long allocatedBytes(com.sun.management.ThreadMXBean allocations, Runnable action) {
        long id = Thread.currentThread().threadId();
        long before = allocations.getThreadAllocatedBytes(id);
        for (int i = 0; i < 20000; i++) action.run();
        return allocations.getThreadAllocatedBytes(id) - before;
    }

    @GameTest
    public void livingIndexMatchesWorldThroughUnloadReloadAndDimensionChange(GameTestHelper test) {
        try (var scope = new Scope()) {
            var level = test.getLevel();
            var cow = EntityType.COW.create(level, EntitySpawnReason.COMMAND);
            cow.setNoAi(true);
            cow.setPos(Vec3.atCenterOf(test.absolutePos(new BlockPos(1, 3, 1))));
            var entities = new ArrayList<Entity>();
            entities.add(cow);
            level.addFreshEntity(cow);
            try {
                // Item-heavy farms must not increase the health indicator candidate count.
                var before = OptimizationFeature.healthIndicatorCandidates(level).size();
                for (int i = 0; i < 80; i++) entities.add(item(level, cow.position(), new ItemStack(Items.STONE)));
                test.assertTrue(OptimizationFeature.healthIndicatorCandidates(level).size() == before,
                        "80 dropped item entities add zero health scan candidates");
                assertIndexMatchesWorld(test, level);
                test.assertTrue(OptimizationFeature.healthIndicatorCandidates(level).contains(cow), "Spawn is indexed immediately");

                var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
                cow.save(output);
                cow.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
                test.assertFalse(OptimizationFeature.healthIndicatorCandidates(level).contains(cow), "Chunk unload drops the entity reference");
                assertIndexMatchesWorld(test, level);
                var reloaded = (LivingEntity) EntityType.loadEntityRecursive(output.buildResult(), level,
                        EntitySpawnReason.LOAD, entity -> entity);
                entities.add(reloaded);
                level.addFreshEntity(reloaded);
                test.assertTrue(OptimizationFeature.healthIndicatorCandidates(level).contains(reloaded), "Reload reindexes the saved entity");
                assertIndexMatchesWorld(test, level);

                var nether = level.getServer().getLevel(net.minecraft.world.level.Level.NETHER);
                // A destination near spawn is accessible; teleport uses the normal entity lifecycle.
                var moved = reloaded.teleport(new TeleportTransition(nether, new Vec3(0, 100, 0), Vec3.ZERO,
                        0, 0, TeleportTransition.DO_NOTHING));
                test.assertTrue(moved != null, "Dimension teleport succeeds");
                entities.add(moved);
                assertIndexMatchesWorld(test, level);
                assertIndexMatchesWorld(test, nether);
                test.assertFalse(OptimizationFeature.healthIndicatorCandidates(level).contains(reloaded), "Old dimension retains no departed entity");

                scope.config.setEnabled(OptimizationFeature.ID, false);
                var offSpawn = EntityType.COW.create(level, EntitySpawnReason.COMMAND);
                offSpawn.setNoAi(true);
                offSpawn.setPos(Vec3.atCenterOf(test.absolutePos(new BlockPos(1, 3, 1))));
                entities.add(offSpawn);
                level.addFreshEntity(offSpawn);
                scope.config.setEnabled(OptimizationFeature.ID, true);
                test.assertTrue(OptimizationFeature.healthIndicatorCandidates(level).contains(offSpawn),
                        "Entities loaded while disabled are immediately available after re-enabling");
                scope.config.setSetting(OptimizationFeature.DISABLE_HEALTH_INDEX, true);
                assertIndexMatchesWorld(test, level);
                scope.config.setSetting(OptimizationFeature.DISABLE_HEALTH_INDEX, false);
                assertIndexMatchesWorld(test, level);
                offSpawn.discard();
                test.assertFalse(OptimizationFeature.healthIndicatorCandidates(level).contains(offSpawn), "Removal is indexed immediately");
            } finally {
                entities.forEach(Entity::discard);
            }
        }
        test.succeed();
    }

    @GameTest
    public void brewingBottleBitsReuseOnlyWhenLiveOccupancyMatches(GameTestHelper test) throws Exception {
        try (var scope = new Scope()) {
            var pos = test.absolutePos(new BlockPos(1, 2, 1));
            test.getLevel().setBlockAndUpdate(pos, Blocks.BREWING_STAND.defaultBlockState());
            var stand = (BrewingStandBlockEntity) test.getLevel().getBlockEntity(pos);
            var bitsMethod = BrewingStandBlockEntity.class.getDeclaredMethod("dodo$unchangedBottleBits");
            bitsMethod.setAccessible(true);
            var vanillaBitsMethod = BrewingStandBlockEntity.class.getDeclaredMethod("getPotionBits");
            vanillaBitsMethod.setAccessible(true);
            var lastBits = BrewingStandBlockEntity.class.getDeclaredField("lastPotionCount");
            lastBits.setAccessible(true);
            try {
                for (int mask = 0; mask < 8; mask++) {
                    for (int slot = 0; slot < 3; slot++) {
                        stand.setItem(slot, (mask & 1 << slot) == 0 ? ItemStack.EMPTY : water());
                    }
                    BrewingStandBlockEntity.serverTick(test.getLevel(), pos, stand.getBlockState(), stand);
                    boolean[] previous = (boolean[]) lastBits.get(stand);
                    boolean[] reused = (boolean[]) bitsMethod.invoke(stand);
                    test.assertTrue(previous == reused, "Unchanged occupancy reuses existing array: mask " + mask);
                    for (int slot = 0; slot < 3; slot++) {
                        test.assertTrue(reused[slot] == ((mask & 1 << slot) != 0), "Correct live occupancy bit");
                        test.assertTrue(test.getLevel().getBlockState(pos).getValue(BrewingStandBlock.HAS_BOTTLE[slot]) == reused[slot],
                                "Visible bottle block state updates on the same tick");
                    }
                    scope.config.setSetting(OptimizationFeature.DISABLE_BREWING_REUSE, true);
                    boolean[] vanilla = (boolean[]) vanillaBitsMethod.invoke(stand);
                    test.assertTrue(bitsMethod.invoke(stand) == null && vanilla != previous && java.util.Arrays.equals(vanilla, reused),
                            "Disabling restores vanilla allocation with identical contents");
                    scope.config.setSetting(OptimizationFeature.DISABLE_BREWING_REUSE, false);
                }
                // No setItem/setChanged notification: live stacks may be mutated by other code.
                stand.getItem(0).setCount(0);
                var changed = (boolean[]) vanillaBitsMethod.invoke(stand);
                test.assertFalse(changed[0], "In-place stack mutation invalidates reuse immediately");
                test.assertTrue(bitsMethod.invoke(stand) == null, "Changed occupancy uses the vanilla fresh-array path");
                scope.config.setEnabled(OptimizationFeature.ID, false);
                test.assertTrue(bitsMethod.invoke(stand) == null, "Master disable restores vanilla path");
            } finally {
                stand.clearContent();
                test.getLevel().removeBlock(pos, false);
            }
        }
        test.succeed();
    }

    @GameTest
    public void brewingTimingFuelAndLiveVodkaToggleMatchVanilla(GameTestHelper test) {
        try (var scope = new Scope()) {
            var level = test.getLevel();
            var positions = List.of(test.absolutePos(new BlockPos(1, 2, 1)), test.absolutePos(new BlockPos(4, 2, 1)));
            var stands = new ArrayList<BrewingStandBlockEntity>();
            try {
                for (var pos : positions) {
                    level.setBlockAndUpdate(pos, Blocks.BREWING_STAND.defaultBlockState());
                    var stand = (BrewingStandBlockEntity) level.getBlockEntity(pos);
                    stands.add(stand);
                    for (int slot = 0; slot < 3; slot++) stand.setItem(slot, water());
                    stand.setItem(3, new ItemStack(Items.WHEAT));
                    stand.setItem(4, new ItemStack(Items.BLAZE_POWDER));
                }
                for (int tick = 0; tick < 460; tick++) {
                    if (tick == 50) scope.config.setEnabled("vodka", false);
                    if (tick == 55) scope.config.setEnabled("vodka", true);
                    for (int mode = 0; mode < 2; mode++) {
                        scope.config.setSetting(OptimizationFeature.DISABLE_BREWING_REUSE, mode == 0);
                        BrewingStandBlockEntity.serverTick(level, positions.get(mode), stands.get(mode).getBlockState(), stands.get(mode));
                    }
                    test.assertTrue(stands.get(0).saveWithoutMetadata(level.registryAccess()).equals(
                                    stands.get(1).saveWithoutMetadata(level.registryAccess())),
                            "Every tick has identical inventory, fuel and brew time: " + tick);
                    test.assertTrue(level.getBlockState(positions.get(0)).equals(level.getBlockState(positions.get(1))),
                            "Bottle block states remain identical");
                    if (tick == 454) test.assertFalse(stands.get(1).getItem(3).isEmpty(), "Brew does not finish early");
                }
                test.assertTrue(stands.get(1).getItem(3).isEmpty(), "Wheat is consumed on completion");
                test.assertTrue(stands.get(1).getItem(0).getHoverName().getString().equals("Vodka"),
                        "Live vodka feature toggle and custom brewing still work");
            } finally {
                stands.forEach(BrewingStandBlockEntity::clearContent);
                positions.forEach(pos -> level.removeBlock(pos, false));
            }
        }
        test.succeed();
    }

    @GameTest
    public void hopperGeometryReuseKeepsItemQueriesFreshAndMinecartsMoving(GameTestHelper test) throws Exception {
        try (var scope = new Scope()) {
            var level = test.getLevel();
            var pos = test.absolutePos(new BlockPos(1, 2, 1));
            level.setBlockAndUpdate(pos, Blocks.HOPPER.defaultBlockState());
            var hopper = (HopperBlockEntity) level.getBlockEntity(pos);
            var entities = new ArrayList<Entity>();
            var cachedBox = HopperBlockEntity.class.getDeclaredField("dodo$pickupBox");
            cachedBox.setAccessible(true);
            try {
                var inside = item(level, Vec3.atCenterOf(pos).add(0, 1, 0), new ItemStack(Items.STONE));
                entities.add(inside);
                var outside = item(level, Vec3.atCenterOf(pos).add(3, 1, 0), new ItemStack(Items.DIRT));
                entities.add(outside);
                assertHopperQueryMatchesVanilla(test, hopper, scope.config);
                AABB firstBox = (AABB) cachedBox.get(hopper);
                test.assertTrue(firstBox != null, "Real hopper query populated the geometry cache");
                HopperBlockEntity.getItemsAtAndAbove(level, hopper);
                test.assertTrue(firstBox == cachedBox.get(hopper), "Repeated query reuses its AABB");
                test.assertTrue(HopperBlockEntity.getItemsAtAndAbove(level, hopper).contains(inside), "Inside item is discovered");
                inside.setPos(outside.position());
                outside.setPos(Vec3.atCenterOf(pos).add(0, 1, 0));
                assertHopperQueryMatchesVanilla(test, hopper, scope.config);
                var fresh = HopperBlockEntity.getItemsAtAndAbove(level, hopper);
                test.assertTrue(fresh.contains(outside) && !fresh.contains(inside), "Movement within the same tick is visible immediately");
                outside.discard();
                test.assertTrue(HopperBlockEntity.getItemsAtAndAbove(level, hopper).isEmpty(), "Removed item is not cached");

                var cart = EntityType.HOPPER_MINECART.create(level, EntitySpawnReason.COMMAND);
                entities.add(cart);
                cart.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
                assertHopperQueryMatchesVanilla(test, cart, scope.config);
                cart.setPos(inside.getX(), inside.getY() - 0.5, inside.getZ());
                assertHopperQueryMatchesVanilla(test, cart, scope.config);
                test.assertTrue(HopperBlockEntity.getItemsAtAndAbove(level, cart).contains(inside), "Moving minecart uses its current pickup area");
                scope.config.setEnabled(OptimizationFeature.ID, false);
                assertHopperQueryMatchesVanilla(test, hopper, scope.config);
            } finally {
                entities.forEach(Entity::discard);
                level.removeBlock(pos, false);
            }
        }
        test.succeed();
    }

    @GameTest
    public void hopperTransferCooldownAndRedstoneLockMatchVanilla(GameTestHelper test) {
        try (var scope = new Scope()) {
            var level = test.getLevel();
            var positions = List.of(test.absolutePos(new BlockPos(1, 2, 1)), test.absolutePos(new BlockPos(4, 2, 1)));
            var hoppers = new ArrayList<HopperBlockEntity>();
            var outputs = new ArrayList<BarrelBlockEntity>();
            var entities = new ArrayList<Entity>();
            try {
                for (var pos : positions) {
                    level.setBlockAndUpdate(pos.below(), Blocks.BARREL.defaultBlockState());
                    level.setBlockAndUpdate(pos, Blocks.HOPPER.defaultBlockState());
                    hoppers.add((HopperBlockEntity) level.getBlockEntity(pos));
                    outputs.add((BarrelBlockEntity) level.getBlockEntity(pos.below()));
                    entities.add(item(level, Vec3.atCenterOf(pos).add(0, 1, 0), new ItemStack(Items.STONE, 32)));
                }
                for (int tick = 0; tick < 40; tick++) {
                    for (int mode = 0; mode < 2; mode++) {
                        scope.config.setSetting(OptimizationFeature.DISABLE_HOPPER_BOX_CACHE, mode == 0);
                        var pos = positions.get(mode);
                        // Hold both hoppers locked for the same six ticks.
                        var state = level.getBlockState(pos).setValue(net.minecraft.world.level.block.HopperBlock.ENABLED,
                                tick < 10 || tick >= 16);
                        level.setBlock(pos, state, 2);
                        HopperBlockEntity.pushItemsTick(level, pos, state, hoppers.get(mode));
                    }
                    test.assertTrue(hoppers.get(0).saveWithoutMetadata(level.registryAccess()).equals(
                                    hoppers.get(1).saveWithoutMetadata(level.registryAccess())),
                            "Hopper contents and cooldown match on every tick: " + tick);
                    test.assertTrue(outputs.get(0).saveWithoutMetadata(level.registryAccess()).equals(
                                    outputs.get(1).saveWithoutMetadata(level.registryAccess())),
                            "Output order and transfer counts match on every tick");
                }
                test.assertTrue(outputs.get(1).getItem(0).getCount() > 0, "Test exercised real item transfer");
            } finally {
                entities.forEach(Entity::discard);
                hoppers.forEach(HopperBlockEntity::clearContent);
                outputs.forEach(BarrelBlockEntity::clearContent);
                positions.forEach(pos -> { level.removeBlock(pos, false); level.removeBlock(pos.below(), false); });
            }
        }
        test.succeed();
    }

    private static void assertIndexMatchesWorld(GameTestHelper test, ServerLevel level) {
        var expected = new HashSet<LivingEntity>();
        for (var entity : level.getAllEntities()) if (entity instanceof LivingEntity living) expected.add(living);
        var actual = OptimizationFeature.healthIndicatorCandidates(level);
        test.assertTrue(new HashSet<>(actual).equals(expected) && actual.size() == expected.size(),
                "Health candidates exactly match loaded living entities, with no duplicates");
    }

    private static void assertHopperQueryMatchesVanilla(GameTestHelper test, Hopper hopper, DodoConfig config) {
        config.setSetting(OptimizationFeature.DISABLE_HOPPER_BOX_CACHE, true);
        var vanilla = HopperBlockEntity.getItemsAtAndAbove(test.getLevel(), hopper);
        config.setSetting(OptimizationFeature.DISABLE_HOPPER_BOX_CACHE, false);
        var optimized = HopperBlockEntity.getItemsAtAndAbove(test.getLevel(), hopper);
        test.assertTrue(vanilla.equals(optimized), "Same items in the same query order as vanilla");
    }

    private static ItemStack water() {
        return PotionContents.createItemStack(Items.POTION, Potions.WATER);
    }

    private static ItemEntity item(ServerLevel level, Vec3 pos, ItemStack stack) {
        var item = new ItemEntity(level, pos.x, pos.y, pos.z, stack);
        item.setNoGravity(true);
        item.setDeltaMovement(Vec3.ZERO);
        level.addFreshEntity(item);
        return item;
    }

    private static final class Scope implements AutoCloseable {
        final DodoConfig config = DodoConfig.getInstance();
        final boolean enabled = config.isEnabled(OptimizationFeature.ID);
        final boolean vodka = config.isEnabled("vodka");
        final Map<String, Boolean> settings = new LinkedHashMap<>();

        Scope() {
            config.setEnabled(OptimizationFeature.ID, true);
            config.setEnabled("vodka", true);
            for (String key : List.of(OptimizationFeature.DISABLE_HEALTH_INDEX,
                    OptimizationFeature.DISABLE_BREWING_REUSE, OptimizationFeature.DISABLE_HOPPER_BOX_CACHE)) {
                settings.put(key, config.getSetting(key, false));
                config.setSetting(key, false);
            }
        }

        @Override public void close() {
            config.setEnabled(OptimizationFeature.ID, enabled);
            config.setEnabled("vodka", vodka);
            settings.forEach(config::setSetting);
        }
    }
}

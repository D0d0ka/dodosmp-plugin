package dodo.dodosmpplugin.command;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.Vec3i;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class WorldBorderTests {
    @GameTest
    public void skipVariantsGroupsOnlyKnownFamiliesAndParsesBothCommandForms(GameTestHelper test) throws Exception {
        var families = Map.of(
                "minecraft:ruined_portal", List.of("ruined_portal", "ruined_portal_desert", "ruined_portal_jungle", "ruined_portal_swamp",
                        "ruined_portal_mountain", "ruined_portal_ocean", "ruined_portal_nether"),
                "minecraft:village", List.of("village_plains", "village_desert", "village_savanna", "village_snowy", "village_taiga"),
                "minecraft:mineshaft", List.of("mineshaft", "mineshaft_mesa"),
                "minecraft:shipwreck", List.of("shipwreck", "shipwreck_beached"),
                "minecraft:ocean_ruin", List.of("ocean_ruin_cold", "ocean_ruin_warm"));
        for (var family : families.entrySet()) {
            for (String path : family.getValue()) {
                String id = "minecraft:" + path;
                test.assertTrue(WorldBorderCommand.surveyType(id, true).equals(family.getKey()), "Variant shares the correct family quota: " + id);
                test.assertTrue(WorldBorderCommand.surveyType(id, false).equals(id), "Default mode preserves the individual variant: " + id);
            }
        }
        for (String id : List.of("minecraft:bastion_remnant", "minecraft:pillager_outpost", "minecraft:ancient_city",
                "minecraft:trial_chambers", "minecraft:trail_ruins", "custom:ruined_portal_desert", "minecraft:ruined_portal_custom")) {
            test.assertTrue(WorldBorderCommand.surveyType(id, true).equals(id), "Unrelated and custom structures are never merged: " + id);
        }
        var server = test.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack();
        for (String command : List.of("calculate 3 skip_variants", "calculate 3 10000 skip_variants",
                "calculate 3", "calculate 3 10000")) {
            var parsed = dispatcher.parse("dodosmpplugin worldborder " + command, source);
            test.assertTrue(parsed.getExceptions().isEmpty() && !parsed.getReader().canRead(), "Supported command parses fully: " + command);
        }
        var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse(
                "dodosmpplugin worldborder calculate 3 10000 ", source)).get();
        test.assertTrue(suggestions.getList().stream().anyMatch(suggestion -> suggestion.getText().equals("skip_variants")),
                "The optional flag is discoverable in command completion");
        test.assertTrue(new WorldBorderCommand.Survey(source, 1, 16, true).progress().contains("variants grouped"),
                "Status identifies grouped variant mode");
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void groupedVariantsShareOneQuotaAndIgnoreUnseenVariantsAfterItIsMet(GameTestHelper test) {
        var level = test.getLevel().getServer().getLevel(Level.NETHER);
        var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        var reference = new AtomicReference<WorldBorderCommand.DimensionScan>();
        var loads = new AtomicInteger();
        String portal = "minecraft:ruined_portal";
        var grouped = new WorldBorderCommand.DimensionScan(level, 2, 2048, true, (x, z) -> {
            int index = loads.getAndIncrement();
            ChunkPos pos = new ChunkPos(x, z);
            var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
            chunk.setPersistedStatus(ChunkStatus.STRUCTURE_STARTS);
            for (var entry : reference.get().ids.entrySet()) {
                String actualId = registry.getKey(entry.getKey()).toString();
                boolean lateVariant = actualId.equals("minecraft:ruined_portal_jungle");
                if (entry.getValue().equals(portal) && ((index == 0 && lateVariant) || (index > 0 && !lateVariant))) continue;
                var piece = new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(0, 40, 0)) {
                    @Override public BoundingBox getBoundingBox() {
                        if (lateVariant) throw new AssertionError("An unseen variant needs no width check after its family's quota is met");
                        return new BoundingBox(0, 40, 0, 7, 50, 7);
                    }
                };
                chunk.setStartForStructure(entry.getKey(), new StructureStart(entry.getKey(), pos, 0, new PiecesContainer(List.of(piece))));
            }
            return CompletableFuture.completedFuture(ChunkResult.of(chunk));
        });
        reference.set(grouped);
        var portalPlacement = grouped.placementTypes.entrySet().stream().filter(entry -> entry.getValue().contains(portal))
                .findFirst().orElseThrow().getKey();
        // Simulate a data pack making multiple portal variants available in this
        // dimension. Two distinct IDs can also have distinct starts in one chunk.
        for (String path : List.of("ruined_portal_desert", "ruined_portal_jungle")) {
            var structure = registry.getOrThrow(ResourceKey.create(Registries.STRUCTURE, Identifier.withDefaultNamespace(path))).value();
            grouped.registerStructure(structure, "minecraft:" + path, portalPlacement);
        }
        test.assertTrue(grouped.structures.containsKey(portal) && !grouped.structures.containsKey("minecraft:ruined_portal_nether"),
                "Initialization creates a family quota rather than per-variant quotas");
        int ticks = 0;
        while (!grouped.tick() && ++ticks < 1000) { /* completed mock IO, no world chunks generated */ }
        test.assertTrue(ticks < 1000 && grouped.failures == 0 && grouped.completedTypes() == grouped.structures.size(),
                "The grouped survey completes without requiring every variant");
        test.assertTrue(grouped.structures.get(portal).found() == 2 && !grouped.needsPlacement(portalPlacement),
                "Distinct variants in one chunk fill the shared count, and all variant placements stop");
        test.assertTrue(grouped.candidates.skipped() > 0 && loads.get() <= 3,
                "Meeting a shared family quota skips the remaining candidates");
        var separate = new WorldBorderCommand.DimensionScan(level, 2, 16);
        test.assertTrue(separate.structures.containsKey("minecraft:ruined_portal_nether"), "Omitting the flag keeps the old behavior");
        test.succeed();
    }

    @GameTest
    public void quotaPruningKeepsOverlappingPlacementsAndVisitsCenterFirst(GameTestHelper test) {
        var state = test.getLevel().getChunkSource().getGeneratorState();
        var first = everyChunkPlacement();
        var second = everyChunkPlacement();
        var firstNeeded = new AtomicBoolean(true);
        var secondNeeded = new AtomicBoolean(true);
        var candidates = new StructureCandidates(state, List.of(first, second), -12, -12, 12, 12,
                0, 0, placement -> placement == first ? firstNeeded.get() : secondNeeded.get());
        ChunkPos firstPos = candidates.next();
        test.assertTrue(firstPos != null && firstPos.x == 0 && firstPos.z == 0, "Search begins at the border center");
        firstNeeded.set(false);
        test.assertTrue(candidates.hasNext(), "Missing types keep the second placement active");
        ChunkPos secondPos = candidates.next();
        test.assertTrue(firstPos.equals(secondPos), "A pruned overlapping placement cannot hide another type's candidate");
        secondNeeded.set(false);
        test.assertFalse(candidates.hasNext(), "Completed quotas skip all remaining placement work");
        test.assertTrue(candidates.visited() == 2 && candidates.skipped() == candidates.total() - 2,
                "Skipped work is reported without visiting the remaining cells");

        var ordered = new StructureCandidates(state, List.of(first), -12, -12, 12, 12);
        int previousRing = 0;
        while (ordered.hasNext()) {
            ChunkPos pos = ordered.next();
            int ring = Math.max(Math.abs(pos.x), Math.abs(pos.z));
            test.assertTrue(ring >= previousRing, "Grid candidates move from inner to outer rings");
            previousRing = ring;
        }
        test.succeed();
    }

    private static StructurePlacement everyChunkPlacement() {
        return new RandomSpreadStructurePlacement(1, 0, RandomSpreadType.LINEAR, 0) {
            @Override protected boolean isPlacementChunk(ChunkGeneratorStructureState ignored, int x, int z) { return true; }
        };
    }

    @GameTest(maxTicks = 200)
    public void quotaSurveyRejectsCrossingBoxesAndStopsUnneededWidthChecks(GameTestHelper test) {
        var level = test.getLevel().getServer().getLevel(Level.NETHER);
        var reference = new AtomicReference<WorldBorderCommand.DimensionScan>();
        var loads = new AtomicInteger();
        int radius = 2048;
        var scan = new WorldBorderCommand.DimensionScan(level, 2, radius, (x, z) -> {
            int index = loads.getAndIncrement();
            ChunkPos pos = new ChunkPos(x, z);
            var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
            chunk.setPersistedStatus(ChunkStatus.STRUCTURE_STARTS);
            for (var structure : reference.get().ids.keySet()) {
                var piece = new BuriedTreasurePieces.BuriedTreasurePiece(new BlockPos(0, 40, 0)) {
                    @Override public BoundingBox getBoundingBox() {
                        if (index >= 3) throw new AssertionError("An extra copy must not need a width check once its quota is met");
                        return new BoundingBox(0, 40, 0, index == 0 ? radius + 1024 : 7, 50, 7);
                    }
                };
                chunk.setStartForStructure(structure, new StructureStart(structure, pos, 0, new PiecesContainer(List.of(piece))));
            }
            return CompletableFuture.completedFuture(ChunkResult.of(chunk));
        });
        reference.set(scan);
        test.assertTrue(!scan.structures.isEmpty(), "The test dimension has multiple structure types");
        int ticks = 0;
        while (!scan.tick() && ++ticks < 1000) { /* completed mock IO, no world chunks generated */ }
        test.assertTrue(ticks < 1000 && scan.failures == 0, "Quota-based survey completes successfully");
        test.assertTrue(scan.completedTypes() == scan.structures.size(), "All variants receive their full quota");
        test.assertTrue(scan.structures.values().stream().allMatch(selection -> selection.found() == 2),
                "The crossing copy is rejected, and extra copies never increase the count");
        test.assertTrue(loads.get() >= 3 && loads.get() <= 4 && scan.candidates.skipped() > 0,
                "Only the required copies and a bounded speculative request are loaded, rather than the whole search area");
        test.succeed();
    }

    @GameTest(maxTicks = 200)
    public void seedCandidatesMatchExhaustiveSearchWithFewerChecks(GameTestHelper test) {
        var level = test.getLevel();
        var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);
        var plains = new FixedBiomeSource(level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS));
        for (long seed : new long[]{123456789012345L, -7346L}) {
            var state = ChunkGeneratorStructureState.createForNormal(level.getChunkSource().randomState(), seed, plains, registry);
            var vanilla = state.possibleStructureSets().stream().map(set -> set.value().placement()).distinct().toList();
            test.assertTrue(vanilla.stream().anyMatch(placement -> placement instanceof ConcentricRingsStructurePlacement),
                    "Test includes actual stronghold ring positions");
            compareCandidates(test, state, vanilla, -200, -200, 200, 200);

            var linear = new RandomSpreadStructurePlacement(32, 8, RandomSpreadType.LINEAR, 10387312);
            var triangular = new RandomSpreadStructurePlacement(Vec3i.ZERO,
                    StructurePlacement.FrequencyReductionMethod.DEFAULT, 0.35f, 7281,
                    Optional.of(new StructurePlacement.ExclusionZone(state.possibleStructureSets().getFirst(), 3)),
                    17, 5, RandomSpreadType.TRIANGULAR);
            // A subclass can redefine the placement rule. It must use the generic fallback.
            var custom = new RandomSpreadStructurePlacement(32, 8, RandomSpreadType.LINEAR, 0) {
                @Override protected boolean isPlacementChunk(ChunkGeneratorStructureState ignored, int x, int z) {
                    return Math.floorMod(x + 2 * z, 7) == 0;
                }
            };
            compareCandidates(test, state, List.of(linear, triangular, custom), -70, -40, 91, 117);
            var duplicate = new RandomSpreadStructurePlacement(32, 8, RandomSpreadType.LINEAR, 10387312);
            compareCandidates(test, state, List.of(linear, duplicate, linear), -70, -40, 91, 117);

            var fast = new StructureCandidates(state, List.of(linear), -70, -40, 91, 117);
            long exhaustiveChecks = 162L * 158;
            test.assertTrue(fast.total() * 100 < exhaustiveChecks,
                    "Spacing-32 placement uses over 100 times fewer placement steps on this search rectangle");
        }
        test.succeed();
    }

    private static void compareCandidates(GameTestHelper test, ChunkGeneratorStructureState state,
                                          List<StructurePlacement> placements, int minX, int minZ, int maxX, int maxZ) {
        var expected = new HashSet<Long>();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (var placement : placements) {
                    if (placement.isStructureChunk(state, x, z)) {
                        expected.add(net.minecraft.world.level.ChunkPos.asLong(x, z));
                        break;
                    }
                }
            }
        }
        var actual = new HashSet<Long>();
        var fast = new StructureCandidates(state, placements, minX, minZ, maxX, maxZ);
        while (fast.hasNext()) {
            var pos = fast.next();
            if (pos != null) test.assertTrue(actual.add(pos.toLong()), "Each candidate is returned only once");
        }
        test.assertTrue(actual.equals(expected), "Seed enumeration returns exactly the same chunks as exhaustive checks");
        test.assertTrue(fast.visited() == fast.total() && fast.uniqueCandidates() == actual.size(),
                "Progress and candidate counts match the completed search");
    }

    @GameTest
    public void completeBlockBoxesAndCountSelection(GameTestHelper test) {
        test.assertTrue(WorldBorderCommand.requiredDiameter(new BoundingBox(0, -64, 0, 0, 320, 0), 0, 0) == 2,
                "A full block extends to max + 1, not just its origin");
        test.assertTrue(WorldBorderCommand.requiredDiameter(new BoundingBox(-5, 0, -5, 4, 1, 4), 0, 0) == 10,
                "A symmetric box exactly fits the border");
        test.assertTrue(WorldBorderCommand.requiredDiameter(new BoundingBox(-9, 0, -3, -2, 1, 6), -4.25, 2.5) == 11,
                "Negative and fractional centers round diameter up");
        test.assertTrue(WorldBorderCommand.requiredDiameter(new BoundingBox(0, 0, 0, 999, 1, 1), 0, 0) == 2000,
                "The entire long structure must fit even when its start is near the center");
        var random = new Random(541);
        long[] sizes = random.longs(400, 1, 20000).toArray();
        for (int count : new int[]{1, 2, 6, 25, 400}) {
            var selection = new WorldBorderCommand.SmallestDiameters(count);
            for (long size : sizes) selection.add(size);
            long[] sorted = sizes.clone();
            Arrays.sort(sorted);
            test.assertTrue(selection.found() == count && selection.required() == sorted[count - 1],
                    "Count-th required diameter matches independent sorting for count " + count);
        }
        var missing = new WorldBorderCommand.SmallestDiameters(3);
        missing.add(10);
        missing.add(10);
        test.assertTrue(missing.found() == 2, "Equal sizes still represent separate structures");
        boolean rejected = false;
        try { missing.required(); } catch (IllegalStateException expected) { rejected = true; }
        test.assertTrue(rejected, "An incomplete search must not return a minimum");
        test.succeed();
    }

    @GameTest(maxTicks = 400)
    public void commandValidationPermissionsAndCancellation(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var messages = new ArrayList<String>();
        var source = server.createCommandSourceStack().withSource(new CommandSource() {
            @Override public void sendSystemMessage(Component text) { messages.add(text.getString()); }
            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        });
        var border = test.getLevel().getWorldBorder();
        double size = border.getSize(), x = border.getCenterX(), z = border.getCenterZ();
        for (String command : new String[]{"calculate 0", "calculate 1001", "calculate 1 0", "calculate 1 100001"}) {
            boolean rejected = false;
            try { dispatcher.execute("dodosmpplugin worldborder " + command, source); }
            catch (CommandSyntaxException expected) { rejected = true; }
            test.assertTrue(rejected, "Invalid arguments are rejected: " + command);
        }
        boolean denied = false;
        try { dispatcher.execute("dodosmpplugin worldborder calculate 1", source.withPermission(PermissionSet.NO_PERMISSIONS)); }
        catch (CommandSyntaxException expected) { denied = true; }
        test.assertTrue(denied, "Non-operators cannot start a survey");
        test.assertTrue(dispatcher.execute("dodosmpplugin worldborder status", source) == 0, "Initially idle");
        if (server.getWorldData().worldGenOptions().generateStructures()) {
            test.assertTrue(dispatcher.execute("dodosmpplugin worldborder calculate 2 128", source) == 1, "Starts a survey");
            try {
                test.assertTrue(dispatcher.execute("dodosmpplugin worldborder calculate 1", source) == 0, "Duplicate survey is rejected");
                test.assertTrue(dispatcher.execute("dodosmpplugin worldborder status", source) == 1, "Reports active survey");
            } finally { dispatcher.execute("dodosmpplugin worldborder cancel", source); }
            test.assertTrue(dispatcher.execute("dodosmpplugin worldborder status", source) == 0, "Cancellation releases the survey");
        } else {
            test.assertTrue(dispatcher.execute("dodosmpplugin worldborder calculate 1", source) == 0, "Disabled generation is reported");
        }
        test.assertTrue(size == border.getSize() && x == border.getCenterX() && z == border.getCenterZ(),
                "The survey does not change the world border");
        // The GameTest server disables structure generation. Exercise the survey
        // engine directly as well as verifying the public command's guard above.
        messages.clear();
        var survey = new WorldBorderCommand.Survey(source, 1, 32);
        test.succeedWhen(() -> {
            test.assertTrue(survey.tick(), "A bounded survey finishes across all dimensions");
            test.assertTrue(messages.stream().anyMatch(message -> message.contains("Survey complete")),
                    "Completion is sent to the requester");
            test.assertTrue(messages.stream().anyMatch(message -> message.contains("A common size cannot be recommended")),
                    "A tiny search area cannot silently claim to contain every structure");
            test.assertTrue(size == border.getSize() && x == border.getCenterX() && z == border.getCenterZ(),
                    "Completing a survey also preserves the border");
        });
    }

    @GameTest(maxTicks = 400)
    public void structureChunkRequestCompletesWithoutBlockingTicks(GameTestHelper test) {
        var future = WorldBorderCommand.loadStructureChunk(test.getLevel(), 1300, -1300);
        test.succeedWhen(() -> {
            test.assertTrue(future.isDone(), "Asynchronous structure metadata is ready");
            var chunk = future.join().orElse(null);
            test.assertTrue(chunk != null && chunk.getPos().x == 1300 && chunk.getPos().z == -1300,
                    "The actual requested chunk is returned");
            test.assertTrue(chunk.getPersistedStatus().isOrAfter(ChunkStatus.STRUCTURE_STARTS),
                    "Structure starts are available without full terrain generation");
        });
    }
}

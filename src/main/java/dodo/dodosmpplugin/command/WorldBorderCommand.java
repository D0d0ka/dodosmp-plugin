package dodo.dodosmpplugin.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dodo.dodosmpplugin.DodosmpPlugin;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/** Bounded, incremental survey of real structure starts; never changes the border. */
public final class WorldBorderCommand {
    private static final Map<MinecraftServer, Survey> SURVEYS = new IdentityHashMap<>();
    private static final int DEFAULT_RADIUS = 10_000;
    private static final int MAX_PENDING = 16;
    private static final TicketType SURVEY_TICKET = Registry.register(BuiltInRegistries.TICKET_TYPE,
            DodosmpPlugin.id("worldborder_survey"),
            new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE));
    // The ticket API expresses levels relative to FULL. A negative radius keeps
    // only STRUCTURE_STARTS available, without loading terrain or ticking entities.
    private static final int TICKET_RADIUS = ChunkLevel.byStatus(FullChunkStatus.FULL)
            - ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS);

    private WorldBorderCommand() {}

    public static void registerEvents() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            Survey survey = SURVEYS.get(server);
            if (survey == null) return;
            try {
                if (survey.tick()) SURVEYS.remove(server);
            } catch (Exception exception) {
                SURVEYS.remove(server);
                survey.source.sendFailure(Component.literal("World border survey failed; no result will be reported."));
                DodosmpPlugin.LOGGER.error("World border survey failed", exception);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(SURVEYS::remove);
    }

    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("worldborder")
                .then(Commands.literal("calculate")
                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 1000))
                                .executes(ctx -> start(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "count"), DEFAULT_RADIUS, false))
                                .then(Commands.literal("skip_variants").executes(ctx -> start(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "count"), DEFAULT_RADIUS, true)))
                                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 100_000))
                                        .executes(ctx -> start(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "count"),
                                                IntegerArgumentType.getInteger(ctx, "radius"), false))
                                        .then(Commands.literal("skip_variants").executes(ctx -> start(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "count"), IntegerArgumentType.getInteger(ctx, "radius"), true))))))
                .then(Commands.literal("status").executes(ctx -> {
                    Survey survey = SURVEYS.get(ctx.getSource().getServer());
                    ctx.getSource().sendSystemMessage(Component.literal(survey == null
                            ? "No world border survey is running." : survey.progress()));
                    return survey == null ? 0 : 1;
                }))
                .then(Commands.literal("cancel").executes(ctx -> {
                    Survey survey = SURVEYS.remove(ctx.getSource().getServer());
                    if (survey == null) {
                        ctx.getSource().sendFailure(Component.literal("No world border survey is running."));
                        return 0;
                    }
                    survey.source.sendSystemMessage(Component.literal("World border survey cancelled."));
                    return 1;
                }));
    }

    private static int start(CommandSourceStack source, int count, int radius, boolean skipVariants) {
        if (SURVEYS.containsKey(source.getServer())) {
            source.sendFailure(Component.literal("A survey is already running. Use /dodosmpplugin worldborder status or /dodosmpplugin worldborder cancel."));
            return 0;
        }
        if (!source.getServer().getWorldData().worldGenOptions().generateStructures()) {
            source.sendFailure(Component.literal("Structure generation is disabled for this world."));
            return 0;
        }
        SURVEYS.put(source.getServer(), new Survey(source, count, radius, skipVariants));
        source.sendSystemMessage(Component.literal("Searching for " + count
                + " complete copies of every structure type in each dimension, within ±" + radius
                + " blocks of the current border center. " + variantMode(skipVariants)
                + " Candidates are searched from the center outward; each type is skipped once enough complete copies fit. Only selected candidates need full bounding-box checks. The survey may take time and create structure chunk data."
                + " Progress: /dodosmpplugin worldborder status; cancel: /dodosmpplugin worldborder cancel."));
        return 1;
    }

    private static String variantMode(boolean skipVariants) {
        return skipVariants ? "Variants are grouped by structure family." : "Structure variants are counted separately.";
    }

    /** Explicit vanilla families; custom IDs and unrelated jigsaw structures stay separate. */
    static String surveyType(String id, boolean skipVariants) {
        if (!skipVariants) return id;
        return switch (id) {
            case "minecraft:ruined_portal", "minecraft:ruined_portal_desert", "minecraft:ruined_portal_jungle",
                    "minecraft:ruined_portal_swamp", "minecraft:ruined_portal_mountain", "minecraft:ruined_portal_ocean",
                    "minecraft:ruined_portal_nether" -> "minecraft:ruined_portal";
            case "minecraft:village_plains", "minecraft:village_desert", "minecraft:village_savanna",
                    "minecraft:village_snowy", "minecraft:village_taiga" -> "minecraft:village";
            case "minecraft:mineshaft", "minecraft:mineshaft_mesa" -> "minecraft:mineshaft";
            case "minecraft:shipwreck", "minecraft:shipwreck_beached" -> "minecraft:shipwreck";
            case "minecraft:ocean_ruin_cold", "minecraft:ocean_ruin_warm" -> "minecraft:ocean_ruin";
            default -> id;
        };
    }

    /** Inclusive block boxes occupy space through max + 1; Y does not affect a world border. */
    public static long requiredDiameter(BoundingBox box, double centerX, double centerZ) {
        double half = Math.max(Math.max(Math.abs(box.minX() - centerX), Math.abs(box.maxX() + 1.0 - centerX)),
                Math.max(Math.abs(box.minZ() - centerZ), Math.abs(box.maxZ() + 1.0 - centerZ)));
        return Math.max(1L, (long) Math.ceil(half * 2.0));
    }

    static CompletableFuture<ChunkResult<ChunkAccess>> loadStructureChunk(ServerLevel level, int x, int z) {
        var pos = new ChunkPos(x, z);
        level.getChunkSource().addTicketWithRadius(SURVEY_TICKET, pos, TICKET_RADIUS);
        // getChunkFuture managed-blocks on the server thread. Its off-thread branch
        // schedules the request on that thread and returns a nonblocking future.
        return CompletableFuture.supplyAsync(() -> level.getChunkSource()
                .getChunkFuture(x, z, ChunkStatus.STRUCTURE_STARTS, true)).thenCompose(future -> future)
                .whenComplete((result, failure) -> level.getServer().execute(() ->
                        level.getChunkSource().removeTicketWithRadius(SURVEY_TICKET, pos, TICKET_RADIUS)));
    }

    /** Keeps only the count smallest diameters: the largest retained value is the required count-th. */
    public static final class SmallestDiameters {
        private final int count;
        private final PriorityQueue<Long> sizes = new PriorityQueue<>(Comparator.reverseOrder());

        public SmallestDiameters(int count) {
            if (count < 1) throw new IllegalArgumentException("count must be positive");
            this.count = count;
        }

        public void add(long size) {
            if (sizes.size() < count) sizes.add(size);
            else if (size < sizes.peek()) {
                sizes.poll();
                sizes.add(size);
            }
        }

        public int found() { return sizes.size(); }
        public long required() {
            if (sizes.size() < count) throw new IllegalStateException("Not enough structures");
            return sizes.peek();
        }
    }

    static final class Survey {
        final CommandSourceStack source;
        final int count;
        final int radius;
        final boolean skipVariants;
        final List<ServerLevel> levels = new ArrayList<>();
        int nextLevel;
        int ticks;
        DimensionScan scan;
        long commonSize = 1;
        boolean complete = true;

        Survey(CommandSourceStack source, int count, int radius) {
            this(source, count, radius, false);
        }

        Survey(CommandSourceStack source, int count, int radius, boolean skipVariants) {
            this.source = source;
            this.count = count;
            this.radius = radius;
            this.skipVariants = skipVariants;
            source.getServer().getAllLevels().forEach(levels::add);
        }

        boolean tick() {
            if (scan == null) {
                if (nextLevel == levels.size()) {
                    source.sendSystemMessage(Component.literal(complete
                            ? "Survey complete. Recommended common diameter for all dimensions: " + commonSize
                                    + " blocks. This fits the confirmed copies; the survey stops each type at its requested count. The border was not changed."
                            : "Survey complete, but not enough copies of every structure were found. A common size cannot be recommended; increase the search radius."));
                    return true;
                }
                scan = new DimensionScan(levels.get(nextLevel++), count, radius, skipVariants);
            }
            if (scan.tick()) {
                report();
                scan = null;
            }
            if (++ticks % 600 == 0) source.sendSystemMessage(Component.literal(progress()));
            return false;
        }

        String progress() {
            return "World border (" + (skipVariants ? "variants grouped" : "variants separate") + "): dimension " + nextLevel + "/" + levels.size()
                    + (scan == null ? " complete." : ", " + scan.name() + ": "
                    + String.format(Locale.ROOT, "%.1f%%", scan.candidates.total() == 0 ? 100.0
                            : 100.0 * (scan.candidates.visited() + scan.candidates.skipped()) / scan.candidates.total())
                    + "; types complete: " + scan.completedTypes() + "/" + scan.structures.size()
                    + "; placement cells skipped: " + scan.candidates.skipped()
                    + "; structure chunks checked: " + scan.checked + ", pending: " + scan.pending.size() + ".");
        }

        void report() {
            if (scan.structures.isEmpty()) {
                source.sendSystemMessage(Component.literal(scan.name() + ": no generatable structures."));
                return;
            }
            var missing = new ArrayList<String>();
            long size = 1;
            String limiting = "";
            for (var entry : scan.structures.entrySet()) {
                if (entry.getValue().found() < count) {
                    missing.add(entry.getKey() + " (" + entry.getValue().found() + "/" + count + ")");
                } else if (entry.getValue().required() > size) {
                    size = entry.getValue().required();
                    limiting = entry.getKey();
                }
            }
            String center = Double.toString(scan.centerX) + " " + Double.toString(scan.centerZ);
            if (!missing.isEmpty() || scan.failures > 0) {
                complete = false;
                source.sendSystemMessage(Component.literal(scan.name() + ": incomplete result. Missing: "
                        + String.join(", ", missing) + ". Unread chunks: " + scan.failures + "."));
            } else {
                commonSize = Math.max(commonSize, size);
                source.sendSystemMessage(Component.literal(scan.name() + ": recommended diameter for the confirmed structures: " + size
                        + "; center: " + center + "; limiting structure: " + limiting + ". At least " + count + " copies of each type."
                        + " To apply in this dimension: /worldborder center " + center + " and /worldborder set " + size));
            }
        }
    }

    static final class DimensionScan {
        final ServerLevel level;
        final ChunkGeneratorStructureState state;
        final StructureCandidates candidates;
        final Map<String, SmallestDiameters> structures = new LinkedHashMap<>();
        final Map<Structure, String> ids = new IdentityHashMap<>();
        final Map<StructurePlacement, List<String>> placementTypes = new IdentityHashMap<>();
        final Map<Structure, LongOpenHashSet> confirmedStarts = new IdentityHashMap<>();
        final List<Pending> pending = new ArrayList<>();
        final int count;
        final boolean skipVariants;
        final BiFunction<Integer, Integer, CompletableFuture<ChunkResult<ChunkAccess>>> loader;
        final double centerX;
        final double centerZ;
        final int radius;
        long checked;
        int failures;
        ChunkPos deferred;
        StructurePlacement deferredPlacement;

        private record Pending(StructurePlacement placement, CompletableFuture<ChunkResult<ChunkAccess>> future) {}

        DimensionScan(ServerLevel level, int count, int radius) {
            this(level, count, radius, false);
        }

        DimensionScan(ServerLevel level, int count, int radius, boolean skipVariants) {
            this(level, count, radius, skipVariants, (x, z) -> loadStructureChunk(level, x, z));
        }

        DimensionScan(ServerLevel level, int count, int radius,
                      BiFunction<Integer, Integer, CompletableFuture<ChunkResult<ChunkAccess>>> loader) {
            this(level, count, radius, false, loader);
        }

        DimensionScan(ServerLevel level, int count, int radius, boolean skipVariants,
                      BiFunction<Integer, Integer, CompletableFuture<ChunkResult<ChunkAccess>>> loader) {
            this.level = level;
            this.loader = loader;
            this.radius = radius;
            this.count = count;
            this.skipVariants = skipVariants;
            WorldBorder border = level.getWorldBorder();
            centerX = border.getCenterX();
            centerZ = border.getCenterZ();
            int limit = border.getAbsoluteMaxSize();
            int minX = Math.floorDiv((int) Math.floor(Math.max(-limit, centerX - radius)), 16);
            int maxX = Math.floorDiv((int) Math.floor(Math.min(limit - 1, centerX + radius)), 16);
            int minZ = Math.floorDiv((int) Math.floor(Math.max(-limit, centerZ - radius)), 16);
            int maxZ = Math.floorDiv((int) Math.floor(Math.min(limit - 1, centerZ + radius)), 16);
            state = level.getChunkSource().getGeneratorState();
            var biomes = level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes();
            var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
            var allPlacements = new ArrayList<StructurePlacement>();
            for (var set : state.possibleStructureSets()) {
                allPlacements.add(set.value().placement());
                for (var entry : set.value().structures()) {
                    Structure structure = entry.structure().value();
                    if (structure.biomes().stream().noneMatch(biomes::contains)) continue;
                    registerStructure(structure, registry.getKey(structure).toString(), set.value().placement());
                }
            }
            candidates = new StructureCandidates(state, allPlacements, minX, minZ, maxX, maxZ,
                    centerX, centerZ, this::needsPlacement);
        }

        String name() { return level.dimension().identifier().toString(); }

        void registerStructure(Structure structure, String id, StructurePlacement placement) {
            String type = surveyType(id, skipVariants);
            ids.put(structure, type);
            structures.computeIfAbsent(type, ignored -> new SmallestDiameters(count));
            // A copy is identified by its actual structure ID and start chunk,
            // even when different IDs share one quota.
            confirmedStarts.computeIfAbsent(structure, ignored -> new LongOpenHashSet());
            var typeIds = placementTypes.computeIfAbsent(placement, ignored -> new ArrayList<>());
            if (!typeIds.contains(type)) typeIds.add(type);
        }

        int completedTypes() {
            return (int) structures.values().stream().filter(selection -> selection.found() >= count).count();
        }

        boolean needsPlacement(StructurePlacement placement) {
            return placementTypes.getOrDefault(placement, List.of()).stream()
                    .anyMatch(id -> structures.get(id).found() < count);
        }

        int requestBudget(StructurePlacement placement) {
            int missing = placementTypes.getOrDefault(placement, List.of()).stream()
                    .mapToInt(id -> Math.max(0, count - structures.get(id).found())).max().orElse(0);
            // One speculative request avoids serial IO without generating a large
            // batch for a type that only needs one more confirmed copy.
            return Math.min(MAX_PENDING, missing + 1);
        }

        boolean tick() {
            if (structures.isEmpty()) return true;
            for (var iterator = pending.iterator(); iterator.hasNext();) {
                var future = iterator.next().future;
                if (!future.isDone()) continue;
                iterator.remove();
                ChunkAccess chunk = future.join().orElse(null);
                if (chunk == null) {
                    failures++;
                    continue;
                }
                checked++;
                for (var entry : chunk.getAllStarts().entrySet()) {
                    String id = ids.get(entry.getKey());
                    if (id == null || structures.get(id).found() >= count || !entry.getValue().isValid()) continue;
                    BoundingBox box = entry.getValue().getBoundingBox();
                    long size = requiredDiameter(box, centerX, centerZ);
                    int limit = level.getWorldBorder().getAbsoluteMaxSize();
                    if (size <= 2L * radius && size <= WorldBorder.MAX_SIZE
                            && box.minX() >= -limit && box.maxX() < limit
                            && box.minZ() >= -limit && box.maxZ() < limit
                            && confirmedStarts.get(entry.getKey()).add(entry.getValue().getChunkPos().toLong())) structures.get(id).add(size);
                }
            }
            long deadline = System.nanoTime() + 2_000_000L;
            int requests = 0;
            int steps = 0;
            while ((deferred != null || candidates.hasNext()) && pending.size() < MAX_PENDING && requests < MAX_PENDING && steps++ < 4096
                    && System.nanoTime() < deadline) {
                if (deferred == null) {
                    deferred = candidates.next();
                    if (deferred == null) continue;
                    deferredPlacement = candidates.lastPlacement();
                }
                if (!needsPlacement(deferredPlacement)) { deferred = null; continue; }
                long inFlight = pending.stream().filter(request -> request.placement == deferredPlacement).count();
                if (inFlight >= requestBudget(deferredPlacement)) break;
                pending.add(new Pending(deferredPlacement, loader.apply(deferred.x, deferred.z)));
                deferred = null;
                requests++;
            }
            return deferred == null && !candidates.hasNext() && pending.isEmpty();
        }
    }
}

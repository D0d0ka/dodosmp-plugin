package dodo.dodosmpplugin.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dodo.dodosmpplugin.DodosmpPlugin;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Incremental full-terrain pregeneration with temporary, non-ticking chunk tickets. */
public final class PregenerationCommand {
    private static final Map<MinecraftServer, Job> JOBS = new IdentityHashMap<>();
    private static final int MAX_PENDING = 8;
    private static final TicketType PREGEN_TICKET = Registry.register(BuiltInRegistries.TICKET_TYPE,
            DodosmpPlugin.id("pregeneration"),
            new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE));

    private PregenerationCommand() {}

    public static boolean keepsServerAwake(MinecraftServer server) {
        Job job = JOBS.get(server);
        return job != null && (!job.paused || job.stopping() || !job.pending.isEmpty());
    }

    public static void registerEvents() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            Job job = JOBS.get(server);
            if (job == null) return;
            try {
                if (job.tick()) JOBS.remove(server);
            } catch (Exception exception) {
                job.fail("Unexpected error: " + exception.getClass().getSimpleName());
                DodosmpPlugin.LOGGER.error("Chunk pregeneration failed", exception);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            Job job = JOBS.get(server);
            if (job != null) job.cancelled = true;
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(JOBS::remove);
    }

    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("pregen")
                .then(Commands.literal("start")
                        .then(Commands.argument("radius", IntegerArgumentType.integer(1, 100_000))
                                .executes(ctx -> start(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "radius"), PregenerationArea.Shape.CIRCLE))
                                .then(Commands.literal("circle").executes(ctx -> start(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "radius"), PregenerationArea.Shape.CIRCLE)))
                                .then(Commands.literal("square").executes(ctx -> start(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "radius"), PregenerationArea.Shape.SQUARE)))))
                .then(Commands.literal("status").executes(ctx -> {
                    Job job = JOBS.get(ctx.getSource().getServer());
                    ctx.getSource().sendSystemMessage(Component.literal(job == null
                            ? "No chunk pregeneration is running." : job.progress()));
                    return job == null ? 0 : 1;
                }))
                .then(Commands.literal("pause").executes(ctx -> setPaused(ctx.getSource(), true)))
                .then(Commands.literal("resume").executes(ctx -> setPaused(ctx.getSource(), false)))
                .then(Commands.literal("cancel").executes(ctx -> cancel(ctx.getSource())));
    }

    private static int start(CommandSourceStack source, int radius, PregenerationArea.Shape shape) {
        if (JOBS.containsKey(source.getServer())) {
            source.sendFailure(Component.literal("A pregeneration job already exists. Use /dodosmpplugin pregen status, resume or cancel."));
            return 0;
        }
        Job job = new Job(source, new PregenerationArea(radius, shape));
        JOBS.put(source.getServer(), job);
        source.sendSystemMessage(Component.literal("Starting " + job.shapeName() + " pregeneration in " + job.dimensionName()
                + " around X=0, Z=0: radius " + radius + " blocks, " + job.area.total + " target chunks."
                + " Existing chunks are reused. Progress: /dodosmpplugin pregen status; pause or cancel with /dodosmpplugin pregen pause|cancel."));
        return 1;
    }

    private static int setPaused(CommandSourceStack source, boolean paused) {
        Job job = JOBS.get(source.getServer());
        if (job == null) {
            source.sendFailure(Component.literal("No chunk pregeneration is running."));
            return 0;
        }
        if (job.stopping()) {
            source.sendFailure(Component.literal("Pregeneration is stopping; waiting for in-flight chunks to finish."));
            return 0;
        }
        if (job.paused == paused) {
            source.sendFailure(Component.literal(paused ? "Pregeneration is already paused." : "Pregeneration is already running."));
            return 0;
        }
        job.paused = paused;
        source.sendSystemMessage(Component.literal(paused
                ? "Pregeneration paused. In-flight chunks may finish. Use /dodosmpplugin pregen resume to continue."
                : "Pregeneration resumed."));
        return 1;
    }

    private static int cancel(CommandSourceStack source) {
        Job job = JOBS.get(source.getServer());
        if (job == null) {
            source.sendFailure(Component.literal("No chunk pregeneration is running."));
            return 0;
        }
        if (job.stopping()) {
            source.sendFailure(Component.literal("Pregeneration is already stopping; waiting for in-flight chunks to finish."));
            return 0;
        }
        job.cancelled = true;
        if (job.pending.isEmpty()) {
            job.reportFinish();
            JOBS.remove(source.getServer());
        } else {
            source.sendSystemMessage(Component.literal("Cancelling pregeneration. No new chunks will be requested; waiting for "
                    + job.pending.size() + " in-flight chunks. Completed chunks are kept."));
        }
        return 1;
    }

    /** Called on the server thread; completes only after its temporary ticket is released. */
    static CompletableFuture<ChunkResult<ChunkAccess>> generateChunk(ServerLevel level, ChunkPos pos) {
        level.getChunkSource().addTicketWithRadius(PREGEN_TICKET, pos, 0);
        var delivered = new CompletableFuture<ChunkResult<ChunkAccess>>();
        try {
            // The off-thread branch schedules the request without managed-blocking
            // the server thread. FULL includes terrain, features and lighting.
            CompletableFuture.supplyAsync(() -> level.getChunkSource().getChunkFuture(pos.x, pos.z, ChunkStatus.FULL, true))
                    .thenCompose(future -> future)
                    .whenComplete((result, failure) -> level.getServer().execute(() -> {
                        level.getChunkSource().removeTicketWithRadius(PREGEN_TICKET, pos, 0);
                        if (failure == null) delivered.complete(result);
                        else delivered.completeExceptionally(failure);
                    }));
        } catch (RuntimeException exception) {
            level.getChunkSource().removeTicketWithRadius(PREGEN_TICKET, pos, 0);
            throw exception;
        }
        return delivered;
    }

    private record Pending(ChunkPos pos, CompletableFuture<ChunkResult<ChunkAccess>> future) {}

    static final class Job {
        final CommandSourceStack source;
        final ServerLevel level;
        final PregenerationArea area;
        final List<Pending> pending = new ArrayList<>();
        long completed;
        int ticks;
        int failures;
        boolean paused;
        boolean cancelled;
        String firstFailure;

        Job(CommandSourceStack source, PregenerationArea area) {
            this.source = source;
            level = source.getLevel();
            this.area = area;
        }

        String dimensionName() { return level.dimension().identifier().toString(); }
        String shapeName() { return area.shape.name().toLowerCase(Locale.ROOT); }
        boolean stopping() { return cancelled || firstFailure != null; }

        void fail(String reason) {
            failures++;
            if (firstFailure == null) {
                firstFailure = reason;
                source.sendFailure(Component.literal("Pregeneration is stopping after an error: " + reason));
            }
        }

        String progress() {
            String state = firstFailure != null ? "stopping after an error" : cancelled ? "cancelling" : paused ? "paused" : "running";
            return "Pregeneration " + state + ": " + dimensionName() + ", " + shapeName() + ", center X=0, Z=0, radius "
                    + area.radius + " blocks; " + completed + "/" + area.total + " chunks ("
                    + String.format(Locale.ROOT, "%.1f%%", 100.0 * completed / area.total) + "); in flight: "
                    + pending.size() + "; failed: " + failures + ".";
        }

        boolean tick() {
            for (var iterator = pending.iterator(); iterator.hasNext();) {
                Pending request = iterator.next();
                if (!request.future.isDone()) continue;
                iterator.remove();
                try {
                    var result = request.future.join();
                    ChunkAccess chunk = result.orElse(null);
                    if (chunk == null) fail("Chunk " + request.pos.x + ", " + request.pos.z + ": " + result.getError());
                    else if (!chunk.getPersistedStatus().isOrAfter(ChunkStatus.FULL)) {
                        fail("Chunk " + request.pos.x + ", " + request.pos.z + " did not reach FULL status.");
                    } else completed++;
                } catch (CompletionException exception) {
                    fail("Chunk " + request.pos.x + ", " + request.pos.z + ": " + exception.getCause());
                    DodosmpPlugin.LOGGER.error("Pregeneration request failed at {} in {}", request.pos, dimensionName(), exception);
                }
            }
            if ((stopping() || !area.hasNext()) && pending.isEmpty()) {
                reportFinish();
                return true;
            }
            if (!paused && !stopping()) {
                long deadline = System.nanoTime() + 2_000_000L;
                int submitted = 0;
                int steps = 0;
                while (area.hasNext() && pending.size() < MAX_PENDING && submitted < 4 && steps++ < 4096
                        && System.nanoTime() < deadline) {
                    ChunkPos pos = area.next();
                    if (pos == null) continue;
                    pending.add(new Pending(pos, generateChunk(level, pos)));
                    submitted++;
                }
            }
            if (++ticks % 600 == 0) source.sendSystemMessage(Component.literal(progress()));
            return false;
        }

        void reportFinish() {
            if (firstFailure != null) {
                source.sendFailure(Component.literal("Pregeneration stopped after an error. " + completed + "/" + area.total
                        + " chunks completed in " + dimensionName() + ". First error: " + firstFailure));
            } else if (cancelled) {
                source.sendSystemMessage(Component.literal("Pregeneration cancelled. " + completed + "/" + area.total
                        + " chunks completed in " + dimensionName() + ". Completed chunks are kept."));
            } else {
                source.sendSystemMessage(Component.literal("Pregeneration complete: " + completed + " chunks in " + dimensionName()
                        + ", " + shapeName() + ", center X=0, Z=0, radius " + area.radius
                        + " blocks. Temporary tickets released. Chunks are saved by normal unloading and server saves."));
            }
        }
    }
}

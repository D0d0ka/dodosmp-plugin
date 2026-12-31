package dodo.dodosmpplugin.command;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.HashSet;

public final class PregenerationTests {
    @GameTest
    public void areaCoversCircleAndSquareOnceFromTheCenterOut(GameTestHelper test) {
        for (int radius : new int[]{1, 15, 16, 17, 31, 32, 33, 48, 64, 127, 128, 129, 511}) {
            for (var shape : PregenerationArea.Shape.values()) {
                var area = new PregenerationArea(radius, shape);
                var actual = new HashSet<Long>();
                int previousRing = 0;
                while (area.hasNext()) {
                    ChunkPos pos = area.next();
                    if (pos == null) continue;
                    test.assertTrue(actual.add(pos.toLong()), "Every target chunk is returned exactly once");
                    int ring = Math.max(Math.abs(2 * pos.x + 1), Math.abs(2 * pos.z + 1));
                    test.assertTrue(ring >= previousRing, "Chunk rings are visited from the origin outward");
                    previousRing = ring;
                }
                var expected = new HashSet<Long>();
                int bound = (radius + 15) / 16 + 1;
                for (int x = -bound; x <= bound; x++) {
                    for (int z = -bound; z <= bound; z++) {
                        // Independent rectangle/circle intersection oracle.
                        double nearestX = Math.max(x * 16.0, Math.min(0.0, (x + 1) * 16.0));
                        double nearestZ = Math.max(z * 16.0, Math.min(0.0, (z + 1) * 16.0));
                        boolean inside = shape == PregenerationArea.Shape.CIRCLE
                                ? Math.hypot(nearestX, nearestZ) < radius
                                : x * 16L < radius && (x + 1) * 16L > -radius
                                    && z * 16L < radius && (z + 1) * 16L > -radius;
                        if (inside) expected.add(ChunkPos.asLong(x, z));
                    }
                }
                test.assertTrue(actual.equals(expected), "All and only intersecting chunks are returned: " + radius + " " + shape);
                test.assertTrue(area.total == expected.size(), "The precomputed progress total is exact");
            }
        }
        test.assertTrue(new PregenerationArea(1, PregenerationArea.Shape.CIRCLE).total == 4,
                "A tiny radius includes all four chunks sharing block coordinate 0,0");
        test.assertTrue(new PregenerationArea(100_000, PregenerationArea.Shape.SQUARE).total == 156_250_000L,
                "Large areas are counted without allocating a list of chunk positions");
        test.succeed();
    }

    @GameTest
    public void commandsValidateRadiusPermissionsDimensionAndControls(GameTestHelper test) throws Exception {
        var server = test.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var messages = new ArrayList<String>();
        var source = server.createCommandSourceStack().withSource(new CommandSource() {
            @Override public void sendSystemMessage(Component text) { messages.add(text.getString()); }
            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        });
        for (String command : new String[]{"start 0", "start -1", "start 100001", "start 16 triangle"}) {
            boolean rejected = false;
            try { dispatcher.execute("dodosmpplugin pregen " + command, source); }
            catch (CommandSyntaxException expected) { rejected = true; }
            test.assertTrue(rejected, "Invalid pregeneration arguments are rejected: " + command);
        }
        boolean denied = false;
        try { dispatcher.execute("dodosmpplugin pregen start 1", source.withPermission(PermissionSet.NO_PERMISSIONS)); }
        catch (CommandSyntaxException expected) { denied = true; }
        test.assertTrue(denied, "Non-operators cannot generate terrain");
        test.assertTrue(dispatcher.execute("dodosmpplugin pregen status", source) == 0, "Initially idle");
        test.assertFalse(PregenerationCommand.keepsServerAwake(server), "Idle pregeneration preserves empty-server pausing");
        test.assertTrue(dispatcher.execute("dodosmpplugin pregen start 16", source) == 1, "Starts a circular job");
        try {
            test.assertTrue(PregenerationCommand.keepsServerAwake(server), "An active job prevents empty-server pausing");
            test.assertTrue(dispatcher.execute("dodosmpplugin pregen start 17 square", source) == 0, "Duplicate jobs are rejected");
            test.assertTrue(dispatcher.execute("dodosmpplugin pregen pause", source) == 1, "Pauses generation");
            test.assertFalse(PregenerationCommand.keepsServerAwake(server), "A paused job with no pending work allows normal pausing");
            test.assertTrue(dispatcher.execute("dodosmpplugin pregen pause", source) == 0, "Already paused is reported");
            test.assertTrue(dispatcher.execute("dodosmpplugin pregen resume", source) == 1, "Resumes generation");
            test.assertTrue(PregenerationCommand.keepsServerAwake(server), "Resuming prevents empty-server pausing again");
            test.assertTrue(dispatcher.execute("dodosmpplugin pregen resume", source) == 0, "Already running is reported");
            messages.clear();
            dispatcher.execute("dodosmpplugin pregen status", source);
            test.assertTrue(messages.stream().anyMatch(message -> message.contains("circle") && message.contains("center X=0, Z=0")
                    && message.contains("radius 16 blocks") && message.contains("0/4 chunks")), "Reports the fixed center, radius and shape");
        } finally { dispatcher.execute("dodosmpplugin pregen cancel", source); }
        test.assertTrue(dispatcher.execute("dodosmpplugin pregen status", source) == 0, "Cancels before any requests are submitted");
        test.assertFalse(PregenerationCommand.keepsServerAwake(server), "Cancelling restores normal empty-server pausing");
        test.assertTrue(dispatcher.execute("execute in minecraft:the_nether run dodosmpplugin pregen start 16 square", source) == 1,
                "Execute in selects the target dimension");
        try {
            messages.clear();
            dispatcher.execute("dodosmpplugin pregen status", source);
            test.assertTrue(messages.stream().anyMatch(message -> message.contains("minecraft:the_nether") && message.contains("square")),
                    "Status retains the job's dimension regardless of the querying source");
        } finally { dispatcher.execute("dodosmpplugin pregen cancel", source); }
        test.succeed();
    }

    @GameTest(maxTicks = 10000)
    public void pausingSubmitsNothingAndCancellationDrainsFullChunks(GameTestHelper test) {
        var source = test.getLevel().getServer().createCommandSourceStack().withLevel(test.getLevel());
        var job = new PregenerationCommand.Job(source, new PregenerationArea(17, PregenerationArea.Shape.CIRCLE));
        job.paused = true;
        test.assertFalse(job.tick(), "A paused unfinished job remains available to resume");
        test.assertTrue(job.pending.isEmpty() && job.completed == 0, "Pausing submits no chunk requests");
        job.paused = false;
        job.tick();
        int submitted = job.pending.size();
        test.assertTrue(submitted > 0 && submitted <= 4, "Resuming submits a bounded batch");
        job.cancelled = true;
        test.succeedWhen(() -> {
            test.assertTrue(job.tick(), "Cancellation waits for all submitted chunks and ticket cleanup: " + job.progress());
            test.assertTrue(job.pending.isEmpty() && job.completed == submitted && job.failures == 0,
                    "Only already submitted chunks finish, and all reach FULL status");
        });
    }
}

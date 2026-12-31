package dodo.dodosmpplugin.feature;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.DodosmpPlugin;
import dodo.dodosmpplugin.bot.BotPlayer;
import dodo.dodosmpplugin.bot.BotAi;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public final class BotFeature implements DodoFeature {
    public static final String ID = "bots";
    private static final int MAX_BOTS = 64;
    private static final Map<String, BotPlayer> BOTS = new LinkedHashMap<>();
    private static final Map<String, Object> PENDING = new LinkedHashMap<>();
    private static MinecraftServer activeServer;

    @Override public String getId() { return ID; }

    @Override public void register() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> activeServer = server);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            activeServer = null;
            clear();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (!DodoConfig.getInstance().isEnabled(ID)) clear();
            else for (var bot : new ArrayList<>(BOTS.values())) {
                if (!bot.isAlive() || bot.isRemoved() || !bot.connection.isAcceptingMessages()) remove(bot);
            }
        });
        // A real player can always reclaim their name, even while a skin request is running.
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (handler.player instanceof BotPlayer) return;
            String key = key(handler.player.getGameProfile().name());
            PENDING.remove(key);
            BotPlayer bot = BOTS.get(key);
            if (bot != null) remove(bot);
        });
    }

    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("bot")
                .then(Commands.literal("spawn").then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> requestSpawn(ctx.getSource(), StringArgumentType.getString(ctx, "name"), BotAi.IDLE))
                        .then(Commands.argument("ai", StringArgumentType.word())
                                .suggests((ctx, builder) -> net.minecraft.commands.SharedSuggestionProvider.suggest(
                                        java.util.Arrays.stream(BotAi.values()).map(BotAi::id), builder))
                                .executes(ctx -> {
                                    BotAi ai = BotAi.byId(StringArgumentType.getString(ctx, "ai"));
                                    if (ai == null) return fail(ctx.getSource(), "Unknown bot AI. Use idle or stunslam_practice.");
                                    return requestSpawn(ctx.getSource(), StringArgumentType.getString(ctx, "name"), ai);
                                }))))
                .then(Commands.literal("remove").then(Commands.argument("name", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            BOTS.values().forEach(bot -> builder.suggest(bot.getGameProfile().name()));
                            PENDING.keySet().forEach(builder::suggest);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> {
                            String name = StringArgumentType.getString(ctx, "name");
                            BotPlayer bot = BOTS.get(key(name));
                            boolean pending = PENDING.remove(key(name)) != null;
                            if (bot == null && !pending) return fail(ctx.getSource(), "Bot not found: " + name);
                            if (bot != null) remove(bot);
                            ctx.getSource().sendSuccess(() -> Component.literal("Bot removed: " + name), true);
                            return 1;
                        })))
                .then(Commands.literal("clear").executes(ctx -> {
                    int count = BOTS.size() + PENDING.size();
                    clear();
                    ctx.getSource().sendSuccess(() -> Component.literal("Removed " + count + " bots / pending requests."), true);
                    return count;
                }))
                .then(Commands.literal("list").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal("Bots (" + BOTS.size() + "): "
                            + String.join(", ", BOTS.values().stream()
                                    .map(bot -> bot.getGameProfile().name() + " [" + bot.getAi().id() + "]").toList())
                            + "; pending: " + String.join(", ", PENDING.keySet())), false);
                    return BOTS.size();
                }));
    }

    private static int requestSpawn(CommandSourceStack source, String name, BotAi ai) {
        if (!DodoConfig.getInstance().isEnabled(ID)) return fail(source, "Feature 'bots' is disabled.");
        if (!name.matches("[A-Za-z0-9_]{1,16}")) return fail(source, "Use a Minecraft name (1-16 letters, numbers or underscores).");
        String key = key(name);
        if (BOTS.containsKey(key) || PENDING.containsKey(key) || source.getServer().getPlayerList().getPlayerByName(name) != null)
            return fail(source, "This player name is already in use: " + name);
        if (BOTS.size() + PENDING.size() >= MAX_BOTS) return fail(source, "Bot limit reached (" + MAX_BOTS + ").");
        MinecraftServer server = source.getServer();
        ServerLevel level = source.getLevel();
        Vec3 position = source.getPosition();
        var rotation = source.getRotation();
        Object request = new Object();
        PENDING.put(key, request);
        source.sendSuccess(() -> Component.literal("Loading skin and creating bot: " + name), false);
        // Resolve an actual account even on offline-mode servers, whose username cache may contain offline UUIDs.
        CompletableFuture.supplyAsync(() -> server.services().profileRepository().findProfileByName(name)
                        .flatMap(account -> server.services().profileResolver().fetchById(account.id())), net.minecraft.util.Util.ioPool())
                .completeOnTimeout(java.util.Optional.empty(), 15, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete((profile, error) -> server.execute(() -> {
                    if (activeServer != server || PENDING.get(key) != request) return;
                    PENDING.remove(key);
                    if (!DodoConfig.getInstance().isEnabled(ID)) return;
                    if (server.getPlayerList().getPlayerByName(name) != null) {
                        fail(source, "This player name is already in use: " + name);
                        return;
                    }
                    GameProfile skin = profile == null ? null : profile.orElse(null);
                    if (error != null) DodosmpPlugin.LOGGER.warn("Could not load bot skin for {}", name, error);
                    try {
                        spawn(level, position, rotation.y, rotation.x, name, skin, ai);
                        boolean hasSkin = skin != null && !skin.properties().get("textures").isEmpty();
                        source.sendSuccess(() -> Component.literal("Bot created: " + name + " [" + ai.id() + "]"
                                + (hasSkin ? " (player skin)." : " (default skin; player skin unavailable).")), true);
                    } catch (RuntimeException exception) {
                        DodosmpPlugin.LOGGER.error("Could not create bot {}", name, exception);
                        fail(source, "Could not create bot: " + name + ". See server log.");
                    }
                }));
        return 1;
    }

    /** Server-thread API for future controllers and tests. Skin identity never grants player identity. */
    public static BotPlayer spawn(ServerLevel level, Vec3 position, float yaw, float pitch, String name, GameProfile skin) {
        return spawn(level, position, yaw, pitch, name, skin, BotAi.IDLE);
    }

    public static BotPlayer spawn(ServerLevel level, Vec3 position, float yaw, float pitch, String name, GameProfile skin, BotAi ai) {
        if (!DodoConfig.getInstance().isEnabled(ID)) throw new IllegalStateException("Bots are disabled");
        if (BOTS.size() >= MAX_BOTS) throw new IllegalStateException("Bot limit reached");
        if (!name.matches("[A-Za-z0-9_]{1,16}")) throw new IllegalArgumentException("Invalid bot name");
        if (BOTS.containsKey(key(name)) || level.getServer().getPlayerList().getPlayerByName(name) != null)
            throw new IllegalArgumentException("Player name already in use");
        BotPlayer bot = BotPlayer.create(level, position, yaw, pitch, name, skin);
        bot.setAi(ai);
        BOTS.put(key(name), bot);
        return bot;
    }

    public static void remove(BotPlayer bot) {
        if (!BOTS.remove(key(bot.getGameProfile().name()), bot)) return;
        bot.connection.disconnect(Component.literal("Bot removed"));
    }

    private static void clear() {
        PENDING.clear();
        new ArrayList<>(BOTS.values()).forEach(BotFeature::remove);
    }

    private static int fail(CommandSourceStack source, String message) {
        source.sendFailure(Component.literal(message));
        return 0;
    }

    private static String key(String name) { return name.toLowerCase(Locale.ROOT); }
}

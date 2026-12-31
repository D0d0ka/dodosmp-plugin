package dodo.dodosmpplugin.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dodo.dodosmpplugin.anticheat.AntiCheatSettings;
import dodo.dodosmpplugin.anticheat.AntiCheat;
import net.minecraft.server.level.ServerPlayer;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.feature.AntiXrayFeature;
import dodo.dodosmpplugin.feature.CombatLogFeature;
import dodo.dodosmpplugin.feature.OptimizationFeature;
import dodo.dodosmpplugin.feature.ShopFeature;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.commands.ReloadCommand;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class DodoCommand {

    private static final PermissionCheck PERMISSION_CHECK =
            new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER);

    // Teadaolevad seaded koos kirjelduse ja vaikeväärtusega
    private static final Map<String, String> KNOWN_SETTINGS = new LinkedHashMap<>();
    static {
        KNOWN_SETTINGS.put(OptimizationFeature.DISABLE_XP_MERGE, "Lülitab optimeerimismooduli XP-orbide tõhusama koondamise välja");
        KNOWN_SETTINGS.put(OptimizationFeature.DISABLE_HEALTH_INDEX, "Lülitab elunäitude elusolendite indeksi välja");
        KNOWN_SETTINGS.put(OptimizationFeature.DISABLE_BREWING_REUSE, "Lülitab pruulimisaluste muutumatu pudeliseisu massiivi taaskasutuse välja");
        KNOWN_SETTINGS.put(OptimizationFeature.DISABLE_HOPPER_BOX_CACHE, "Lülitab hopper'ite korjamisala geomeetria vahemälu välja");
        KNOWN_SETTINGS.put(OptimizationFeature.DISABLE_GOAL_FLAG_CHECKS, "Lülitab mobide AI tühjade keelulippude kiire kontrolli välja");
        KNOWN_SETTINGS.put(OptimizationFeature.DISABLE_MOVEMENT_BLOCKPOS_CACHE, "Lülitab entity liikumise plokikoordinaatide taaskasutuse välja");
        KNOWN_SETTINGS.put(CombatLogFeature.DURATION, "Combat tag duration in seconds (1–3600, default 30)");
        KNOWN_SETTINGS.put(CombatLogFeature.MAX_DISTANCE, "Maximum horizontal X/Z distance from an opponent in blocks (Y ignored; 0 = unrestricted, default 0)");
        ShopFeature.products().forEach(item -> KNOWN_SETTINGS.put(ShopFeature.priceKey(item),
                "Shop price: settings set shop price " + item + " <price> (at least 1 coin)"));
        KNOWN_SETTINGS.put("auto_reload", "Jooksutab /reload automaatselt, kui crafting feature'i toggledatakse");
        KNOWN_SETTINGS.put("join_message", "Mängijale liitumisel saadetav sõnum (tühi tekst lülitab välja)");
        KNOWN_SETTINGS.put("anti_xray_block", "Dimensiooni peiteplokk: settings set anti_xray_block <dimension> <block>");
        KNOWN_SETTINGS.put("anticheat_log_only", "Ainult logib rikkumisi, ei takista tegevusi");
        KNOWN_SETTINGS.put("anticheat_alerts", "Saadab anticheat teavitused ka operaatoritele");
        KNOWN_SETTINGS.put("anticheat_disable_kick", "Lülitab kaalutud hoiatuspunktidel põhineva kicki välja");
        KNOWN_SETTINGS.put("anticheat_disable_fastbreak", "Lülitab kaevandamiskiiruse kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_fastplace", "Lülitab plokkide paigutamiskiiruse kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_fastplace_punish", "Lubab FastPlace hoiatustel anda kicki punkte (vaikimisi väljas)");
        KNOWN_SETTINGS.put("anticheat_disable_reach", "Lülitab ulatuse ja läbi seina tegevuste kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_combat", "Lülitab ründamissageduse kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_movement", "Lülitab kiiruse, õhus hõljumise ja onGround kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_packets", "Lülitab tegevuspakettide ja timer kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_interactions", "Lülitab entity suhtluse ulatuse, seinte ja tabamispunktide kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_inventory", "Lülitab vigaste inventory klikkide ja inventory spämmi kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_vehicle", "Lülitab vigaste sõidukipakettide ja sõiduki timer kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_abilities", "Lülitab lubamatu lendamisvõime taotluse kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_rotation", "Lülitab võimatute pöördenurkade kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_vertical", "Lülitab Step/HighJump kontrolli välja (allub ka movement lülitile)");
        AntiCheatSettings.NUMBERS.forEach((key, definition) -> KNOWN_SETTINGS.put(key, definition.description()));
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher,
                                CommandBuildContext buildContext,
                                Commands.CommandSelection selection,
                                List<DodoFeature> features) {

        dispatcher.register(
            Commands.literal("dodosmpplugin")
                .requires(source -> PERMISSION_CHECK.check(source.permissions()))
                .then(WorldBorderCommand.command())
                .then(PregenerationCommand.command())
                .then(dodo.dodosmpplugin.feature.BotFeature.command())
                .then(antiCheatAdminCommand())
                .then(Commands.literal("list")
                    .executes(ctx -> executeList(ctx, features)))
                .then(Commands.literal("enable")
                    .then(Commands.argument("feature_id", StringArgumentType.word())
                        .suggests((ctx, b) -> { features.forEach(f -> b.suggest(f.getId())); return b.buildFuture(); })
                        .executes(ctx -> executeToggle(ctx, true, features))))
                .then(Commands.literal("disable")
                    .then(Commands.argument("feature_id", StringArgumentType.word())
                        .suggests((ctx, b) -> { features.forEach(f -> b.suggest(f.getId())); return b.buildFuture(); })
                        .executes(ctx -> executeToggle(ctx, false, features))))
                .then(Commands.literal("settings")
                    .then(Commands.literal("list")
                        .executes(DodoCommand::executeSettingsList)
                        .then(shopPricesCommand(false))
                        .then(Commands.literal("anticheat")
                            .executes(ctx -> executeSettingsList(ctx, true)))
                        .then(Commands.literal("optimization")
                            .executes(DodoCommand::executeOptimizationSettingsList)))
                    .then(Commands.literal("add")
                        .then(moneyCommand(true))
                        .then(alertReceiverCommand(true))
                        .then(Commands.literal("rule")
                            .then(Commands.argument("rule", StringArgumentType.string())
                                .executes(DodoCommand::executeAddRule))))
                    .then(Commands.literal("remove")
                        .then(moneyCommand(false))
                        .then(alertReceiverCommand(false))
                        .then(Commands.literal("rule")
                            .then(Commands.argument("rule_number", IntegerArgumentType.integer(1))
                                .suggests((ctx, b) -> {
                                    int count = DodoConfig.getInstance().getRules().size();
                                    for (int i = 1; i <= count; i++) b.suggest(Integer.toString(i));
                                    return b.buildFuture();
                                })
                                .executes(DodoCommand::executeRemoveRule))))
                    .then(Commands.literal("set")
                        .then(shopPricesCommand(true))
                        .then(antiCheatSettingsCommand())
                        .then(optimizationSettingsCommand())
                        .then(combatNumberSetting(CombatLogFeature.DURATION, 1, 3600))
                        .then(combatNumberSetting(CombatLogFeature.MAX_DISTANCE, 0, 1000000))
                        .then(Commands.literal("anti_xray_block")
                            .then(Commands.argument("dimension", IdentifierArgument.id())
                                .suggests((ctx, b) -> {
                                    ctx.getSource().getServer().getAllLevels().forEach(level -> b.suggest(level.dimension().identifier().toString()));
                                    return b.buildFuture();
                                })
                                .then(Commands.argument("block", IdentifierArgument.id())
                                    .suggests((ctx, b) -> {
                                        DodoConfig.defaultAntiXrayBlocks().values().forEach(b::suggest);
                                        return b.buildFuture();
                                    })
                                    .executes(DodoCommand::executeAntiXrayBlock))))
                        .then(Commands.literal("join_message")
                            .then(Commands.argument("text", StringArgumentType.string())
                                .executes(DodoCommand::executeJoinMessageSet)))
                        .then(Commands.argument("key", StringArgumentType.word())
                            .suggests((ctx, b) -> {
                                KNOWN_SETTINGS.keySet().stream().filter(key -> !isAntiCheatSetting(key) && !isOptimizationSetting(key) && !key.startsWith("shop_price_")).forEach(b::suggest);
                                return b.buildFuture();
                            })
                            .then(Commands.argument("value", BoolArgumentType.bool())
                                .executes(DodoCommand::executeSettingsSet)))))
        );
    }

    private static int executeList(CommandContext<CommandSourceStack> ctx, List<DodoFeature> features) {
        DodoConfig config = DodoConfig.getInstance();
        StringBuilder sb = new StringBuilder("=== DodoSMP Features ===\n");
        for (DodoFeature feature : features) {
            sb.append(config.isEnabled(feature.getId()) ? "[ON]  " : "[OFF] ")
              .append(feature.getId()).append("\n");
        }
        ctx.getSource().sendSystemMessage(Component.literal(sb.toString().trim()));
        return 1;
    }

    private static int executeToggle(CommandContext<CommandSourceStack> ctx,
                                     boolean enable, List<DodoFeature> features) {
        String featureId = StringArgumentType.getString(ctx, "feature_id");
        if (features.stream().noneMatch(f -> f.getId().equals(featureId))) {
            ctx.getSource().sendSystemMessage(Component.literal(
                "Unknown feature: " + featureId + ". Use /dodosmpplugin list to see available features."));
            return 0;
        }

        DodoConfig config = DodoConfig.getInstance();
        config.setEnabled(featureId, enable);
        config.save();

        String action = enable ? "enabled" : "disabled";
        boolean needsReload = featureId.equals("cheaper_golden_apple") || featureId.equals("craftable_god_apple");

        if (needsReload && config.getSetting("auto_reload", false)) {
            ctx.getSource().sendSystemMessage(Component.literal(
                capitalize(featureId) + " " + action + ". Running /reload..."));
            ReloadCommand.reloadPacks(
                ctx.getSource().getServer().getPackRepository().getSelectedPacks()
                    .stream().map(p -> p.getId()).toList(),
                ctx.getSource()
            );
        } else {
            String suffix = needsReload ? " Run /reload for this to take effect."
                    : featureId.equals(AntiXrayFeature.ID) ? " Loaded chunks refresh progressively; no /reload is needed."
                    : " Change takes effect immediately.";
            ctx.getSource().sendSystemMessage(Component.literal(capitalize(featureId) + " " + action + "." + suffix));
        }
        return 1;
    }

    private static int executeSettingsList(CommandContext<CommandSourceStack> ctx) {
        return executeSettingsList(ctx, false);
    }

    private static boolean isAntiCheatSetting(String key) {
        return key.startsWith("anticheat_");
    }

    private static boolean isOptimizationSetting(String key) {
        return key.startsWith(OptimizationFeature.SETTING_PREFIX);
    }

    private static String settingCommandName(String key) {
        if (isOptimizationSetting(key)) return "optimization " + key.substring(OptimizationFeature.SETTING_PREFIX.length());
        return (isAntiCheatSetting(key) ? "anticheat " : "") + key;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> optimizationSettingsCommand() {
        return Commands.literal("optimization")
                .then(Commands.argument("optimization_key", StringArgumentType.word())
                    .suggests((ctx, b) -> {
                        KNOWN_SETTINGS.keySet().stream().filter(DodoCommand::isOptimizationSetting)
                                .map(key -> key.substring(OptimizationFeature.SETTING_PREFIX.length())).forEach(b::suggest);
                        return b.buildFuture();
                    })
                    .then(Commands.argument("value", BoolArgumentType.bool()).executes(ctx -> {
                        String key = OptimizationFeature.SETTING_PREFIX + StringArgumentType.getString(ctx, "optimization_key");
                        if (!KNOWN_SETTINGS.containsKey(key)) {
                            ctx.getSource().sendFailure(Component.literal("Unknown optimization setting. Use /dodosmpplugin settings list optimization."));
                            return 0;
                        }
                        return setBooleanSetting(ctx, key, BoolArgumentType.getBool(ctx, "value"));
                    })));
    }

    private static int executeOptimizationSettingsList(CommandContext<CommandSourceStack> ctx) {
        var config = DodoConfig.getInstance();
        var sb = new StringBuilder("=== DodoSMP Optimization Settings ===\n");
        sb.append("Module: ").append(config.isEnabled(OptimizationFeature.ID) ? "ON" : "OFF").append("\n");
        KNOWN_SETTINGS.forEach((key, description) -> {
            if (isOptimizationSetting(key)) sb.append(settingCommandName(key)).append(" = ")
                    .append(config.getSetting(key, false)).append(" — ").append(description).append("\n");
        });
        ctx.getSource().sendSystemMessage(Component.literal(sb.toString().trim()));
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> antiCheatAdminCommand() {
        var command = Commands.literal("anticheat");
        command.then(Commands.literal("enforce").executes(ctx -> {
            var config = DodoConfig.getInstance();
            config.setEnabled("anticheat", true);
            config.setSetting("anticheat_log_only", false);
            KNOWN_SETTINGS.keySet().stream().filter(key -> key.startsWith("anticheat_disable_"))
                    .forEach(key -> config.setSetting(key, false));
            config.setNumericSetting(AntiCheatSettings.PLACE_INTERVAL,
                    Math.max(200, AntiCheatSettings.number(AntiCheatSettings.PLACE_INTERVAL)));
            config.save();
            ctx.getSource().sendSuccess(() -> Component.literal("Anticheat prevention enabled: monitor OFF, all checks ON, kick ON, placement interval "
                    + AntiCheatSettings.number(AntiCheatSettings.PLACE_INTERVAL) + "ms. "
                    + "FastPlace points: " + (config.getSetting("anticheat_fastplace_punish", false) ? "ON" : "OFF") + ". "
                    + config.getAntiCheatIgnoredPlayers().size() + " ignored player entries remain exempt."), true);
            return 1;
        }));
        for (String action : List.of("points", "reset")) {
            command.then(Commands.literal(action)
                    .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((ctx, b) -> {
                            ctx.getSource().getServer().getPlayerList().getPlayers()
                                    .forEach(player -> b.suggest(player.getGameProfile().name()));
                            return b.buildFuture();
                        })
                        .executes(ctx -> executeWarningPoints(ctx, action.equals("reset")))));
        }
        command.then(Commands.literal("ignore")
                .then(Commands.literal("list").executes(DodoCommand::executeIgnoredList))
                .then(ignoredPlayerCommand(true))
                .then(ignoredPlayerCommand(false)));
        return command;
    }

    private record PlayerIdentity(String identity, String name, ServerPlayer online) {}

    private static PlayerIdentity resolveIdentity(CommandSourceStack source, String input) {
        var players = source.getServer().getPlayerList();
        ServerPlayer online = players.getPlayerByName(input);
        if (online != null) return new PlayerIdentity(online.getUUID().toString(), online.getGameProfile().name(), online);
        try {
            UUID uuid = UUID.fromString(input);
            online = players.getPlayer(uuid);
            return new PlayerIdentity(uuid.toString(), online == null ? uuid.toString() : online.getGameProfile().name(), online);
        } catch (IllegalArgumentException notUuid) {
            if (input.matches("[A-Za-z0-9_]{1,16}")) {
                return new PlayerIdentity("name:" + input.toLowerCase(java.util.Locale.ROOT), input, null);
            }
            source.sendFailure(Component.literal("Use a Minecraft player name or UUID."));
            return null;
        }
    }

    private static int executeWarningPoints(CommandContext<CommandSourceStack> ctx, boolean reset) {
        var target = resolveIdentity(ctx.getSource(), StringArgumentType.getString(ctx, "player"));
        if (target == null) return 0;
        if (target.online() == null) {
            ctx.getSource().sendSuccess(() -> Component.literal(target.name()
                    + ": 0 active warning points (no online session; points clear on disconnect)."), false);
            return 1;
        }
        if (reset) {
            int previous = AntiCheat.resetWarnings(target.online());
            ctx.getSource().sendSuccess(() -> Component.literal("Anticheat points reset for " + target.name()
                    + ": " + previous + " -> 0. Check/ignore settings unchanged."), true);
            return 1;
        }
        var status = AntiCheat.warningStatus(target.online());
        StringBuilder text = new StringBuilder("=== Anticheat: ").append(target.name()).append(" ===\n")
                .append("Points: ").append(status.points()).append("/").append(status.threshold())
                .append(" in the last ").append(status.windowSeconds()).append("s\n")
                .append("Ignored: ").append(status.ignored()).append("; monitor: ").append(status.monitor()).append("\n")
                .append("Points by check: ");
        if (status.byType().isEmpty()) text.append("(none)");
        else status.byType().forEach((type, points) -> text.append(type.id()).append("=").append(points).append(" "));
        ctx.getSource().sendSystemMessage(Component.literal(text.toString().trim()));
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> ignoredPlayerCommand(boolean add) {
        return Commands.literal(add ? "add" : "remove")
                .then(Commands.argument("player", StringArgumentType.word())
                    .suggests((ctx, b) -> {
                        if (add) ctx.getSource().getServer().getPlayerList().getPlayers()
                                .forEach(player -> b.suggest(player.getGameProfile().name()));
                        else DodoConfig.getInstance().getAntiCheatIgnoredPlayers().values().forEach(b::suggest);
                        return b.buildFuture();
                    })
                    .executes(ctx -> {
                        String input = StringArgumentType.getString(ctx, "player");
                        PlayerIdentity target = resolveIdentity(ctx.getSource(), input);
                        if (target == null) return 0;
                        var config = DodoConfig.getInstance();
                        if (add) config.addAntiCheatIgnoredPlayer(target.identity(), target.name());
                        else if (!config.removeAntiCheatIgnoredPlayer(input)) {
                            ctx.getSource().sendFailure(Component.literal("Ignored player not found: " + input));
                            return 0;
                        }
                        if (target.online() != null) AntiCheat.remove(target.online());
                        config.save();
                        ctx.getSource().sendSuccess(() -> Component.literal("Anticheat ignore "
                                + (add ? "added: " : "removed: ") + target.name()
                                + (add ? ". All anticheat checks bypassed; existing points cleared."
                                        : ". Checks resume with fresh state.")), true);
                        return 1;
                    }));
    }

    private static int executeIgnoredList(CommandContext<CommandSourceStack> ctx) {
        var ignored = DodoConfig.getInstance().getAntiCheatIgnoredPlayers();
        StringBuilder text = new StringBuilder("=== Anticheat ignored players ===\n");
        if (ignored.isEmpty()) text.append("(none)");
        ignored.forEach((identity, name) -> text.append(name).append(" [").append(identity).append("]\n"));
        ctx.getSource().sendSystemMessage(Component.literal(text.toString().trim()));
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> combatNumberSetting(String key, int min, int max) {
        return Commands.literal(key).then(Commands.argument("value", IntegerArgumentType.integer(min, max))
                .executes(ctx -> {
                    int value = IntegerArgumentType.getInteger(ctx, "value");
                    var config = DodoConfig.getInstance();
                    config.setNumericSetting(key, value);
                    config.save();
                    ctx.getSource().sendSuccess(() -> Component.literal("Setting '" + key + "' set to " + value + "."), false);
                    return 1;
                }));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> antiCheatSettingsCommand() {
        var command = Commands.literal("anticheat")
                .then(Commands.argument("key", StringArgumentType.word())
                    .suggests((ctx, b) -> {
                        KNOWN_SETTINGS.keySet().stream().filter(DodoCommand::isAntiCheatSetting)
                                .filter(key -> !AntiCheatSettings.NUMBERS.containsKey(key)).forEach(b::suggest);
                        return b.buildFuture();
                    })
                    .then(Commands.argument("value", BoolArgumentType.bool()).executes(DodoCommand::executeAntiCheatSettingsSet)));
        AntiCheatSettings.NUMBERS.forEach((key, definition) -> command.then(Commands.literal(key)
                .then(Commands.argument("value", IntegerArgumentType.integer(definition.min(), definition.max()))
                    .executes(ctx -> {
                        int value = IntegerArgumentType.getInteger(ctx, "value");
                        DodoConfig.getInstance().setNumericSetting(key, value);
                        DodoConfig.getInstance().save();
                        ctx.getSource().sendSuccess(() -> Component.literal("Setting 'anticheat " + key + "' set to " + value + "."), false);
                        return 1;
                    }))));
        return command;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> shopPricesCommand(boolean editable) {
        var shop = Commands.literal("shop").executes(ctx -> showShopPrices(ctx.getSource()));
        var prices = Commands.literal("price").executes(ctx -> showShopPrices(ctx.getSource()));
        var item = Commands.argument("item", StringArgumentType.word())
                .suggests((ctx, builder) -> net.minecraft.commands.SharedSuggestionProvider.suggest(ShopFeature.products(), builder))
                .executes(ctx -> {
                    String id = StringArgumentType.getString(ctx, "item");
                    if (!validShopProduct(ctx.getSource(), id)) return 0;
                    ctx.getSource().sendSystemMessage(Component.literal("[Shop] " + id + ": " + ShopFeature.price(id) + " coins."));
                    return 1;
                });
        if (editable) item.then(Commands.argument("price", IntegerArgumentType.integer(1))
                .executes(ctx -> {
                    String id = StringArgumentType.getString(ctx, "item");
                    if (!validShopProduct(ctx.getSource(), id)) return 0;
                    int value = IntegerArgumentType.getInteger(ctx, "price");
                    var config = DodoConfig.getInstance();
                    config.setNumericSetting(ShopFeature.priceKey(id), value);
                    config.save();
                    ctx.getSource().sendSuccess(() -> Component.literal("[Shop] " + id + " price: " + value + " coins. Takes effect immediately."), true);
                    return 1;
                }));
        return shop.then(prices.then(item));
    }

    private static boolean validShopProduct(CommandSourceStack source, String item) {
        if (ShopFeature.products().contains(item)) return true;
        source.sendFailure(Component.literal("[Shop] Unknown item. Available: " + String.join(", ", ShopFeature.products())));
        return false;
    }

    private static int showShopPrices(CommandSourceStack source) {
        source.sendSystemMessage(ShopFeature.priceList());
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> moneyCommand(boolean add) {
        return Commands.literal("money")
                .then(Commands.argument("player", StringArgumentType.word())
                    .suggests((ctx, builder) -> net.minecraft.commands.SharedSuggestionProvider.suggest(
                            ctx.getSource().getServer().getPlayerList().getPlayers().stream()
                                    .map(player -> player.getGameProfile().name()), builder))
                    .then(Commands.argument("amount", LongArgumentType.longArg(1))
                        .executes(ctx -> {
                            var source = ctx.getSource();
                            var target = resolveIdentity(source, StringArgumentType.getString(ctx, "player"));
                            if (target == null) return 0;
                            if (target.identity().startsWith("name:")) {
                                source.sendFailure(Component.literal("Player is offline. Use their UUID to adjust an offline account."));
                                return 0;
                            }
                            UUID uuid = UUID.fromString(target.identity());
                            long amount = LongArgumentType.getLong(ctx, "amount");
                            var data = ShopFeature.data(source.getServer());
                            if (!(add ? data.credit(uuid, amount) : data.spend(uuid, amount))) {
                                source.sendFailure(Component.literal(add ? "The amount would exceed the maximum balance."
                                        : "Player does not have enough coins. Balance: " + data.get(uuid).coins()));
                                return 0;
                            }
                            source.sendSuccess(() -> Component.literal("[Shop] " + target.name() + ": "
                                    + (add ? "+" : "-") + amount + " coins. Balance: " + data.get(uuid).coins()), true);
                            return 1;
                        })));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> alertReceiverCommand(boolean add) {
        return Commands.literal("anticheat").then(Commands.literal("alerts")
                .then(Commands.argument("player", StringArgumentType.word())
                    .suggests((ctx, b) -> {
                        if (add) ctx.getSource().getServer().getPlayerList().getPlayers()
                                .forEach(player -> b.suggest(player.getGameProfile().name()));
                        else DodoConfig.getInstance().getAntiCheatAlertReceivers().values().forEach(b::suggest);
                        return b.buildFuture();
                    })
                    .executes(ctx -> executeAlertReceiver(ctx, add))));
    }

    private static int executeAlertReceiver(CommandContext<CommandSourceStack> ctx, boolean add) {
        String input = StringArgumentType.getString(ctx, "player");
        DodoConfig config = DodoConfig.getInstance();
        if (!add) {
            if (!config.removeAntiCheatAlertReceiver(input)) {
                ctx.getSource().sendFailure(Component.literal("Alert receiver not found: " + input));
                return 0;
            }
        } else {
            var online = ctx.getSource().getServer().getPlayerList().getPlayerByName(input);
            String identity, name;
            if (online != null) {
                identity = online.getUUID().toString();
                name = online.getGameProfile().name();
            } else {
                try {
                    UUID uuid = UUID.fromString(input);
                    identity = uuid.toString();
                    var player = ctx.getSource().getServer().getPlayerList().getPlayer(uuid);
                    name = player == null ? identity : player.getGameProfile().name();
                } catch (IllegalArgumentException notUuid) {
                    if (!input.matches("[A-Za-z0-9_]{1,16}")) {
                        ctx.getSource().sendFailure(Component.literal("Use a Minecraft player name or UUID."));
                        return 0;
                    }
                    identity = "name:" + input.toLowerCase(java.util.Locale.ROOT);
                    name = input;
                }
            }
            config.addAntiCheatAlertReceiver(identity, name);
        }
        config.save();
        ctx.getSource().sendSuccess(() -> Component.literal("Anticheat alert receiver "
                + (add ? "added: " : "removed: ") + input), false);
        return 1;
    }

    private static int executeAntiCheatSettingsSet(CommandContext<CommandSourceStack> ctx) {
        String key = StringArgumentType.getString(ctx, "key");
        if (!isAntiCheatSetting(key)) {
            ctx.getSource().sendFailure(Component.literal("Unknown anticheat setting: " + key
                    + ". Use /dodosmpplugin settings list anticheat."));
            return 0;
        }
        return executeSettingsSet(ctx);
    }

    private static int executeSettingsList(CommandContext<CommandSourceStack> ctx, boolean antiCheatOnly) {
        DodoConfig config = DodoConfig.getInstance();
        StringBuilder sb = new StringBuilder(antiCheatOnly ? "=== DodoSMP Anticheat Settings ===\n" : "=== DodoSMP Settings ===\n");
        for (Map.Entry<String, String> entry : KNOWN_SETTINGS.entrySet()) {
            if (antiCheatOnly && !isAntiCheatSetting(entry.getKey())) continue;
            if (entry.getKey().startsWith("shop_price_")) {
                String item = entry.getKey().substring("shop_price_".length());
                sb.append("shop price ").append(item).append(" = ").append(ShopFeature.price(item))
                        .append(" — ").append(entry.getValue()).append("\n");
                continue;
            }
            if (CombatLogFeature.isNumericSetting(entry.getKey())) {
                sb.append(entry.getKey()).append(" = ").append(CombatLogFeature.number(entry.getKey()))
                        .append(" — ").append(entry.getValue()).append("\n");
                continue;
            }
            var number = AntiCheatSettings.NUMBERS.get(entry.getKey());
            if (number != null) {
                sb.append("anticheat ").append(entry.getKey()).append(" = ")
                        .append(number.value(config, entry.getKey())).append(" — ").append(entry.getValue()).append("\n");
                continue;
            }
            if (entry.getKey().equals("anti_xray_block")) {
                config.getAntiXrayBlocks().forEach((dimension, block) -> sb.append("anti_xray_block ").append(dimension).append(" = ").append(block).append("\n"));
                continue;
            }
            if (entry.getKey().equals("join_message")) {
                sb.append("join_message = ").append(config.getJoinMessage().isEmpty()
                        ? "(empty)" : config.getJoinMessage())
                  .append(" — ").append(entry.getValue()).append("\n");
                continue;
            }
            boolean val = config.getSetting(entry.getKey(), false);
            sb.append(val ? "[ON]  " : "[OFF] ")
              .append(settingCommandName(entry.getKey()))
              .append(" — ").append(entry.getValue()).append("\n");
        }
        if (antiCheatOnly) {
            sb.append("Alert receivers (including offline):\n");
            if (config.getAntiCheatAlertReceivers().isEmpty()) sb.append("(none)\n");
            config.getAntiCheatAlertReceivers().forEach((identity, name) -> sb.append(name).append(" [").append(identity).append("]\n"));
            sb.append("Ignored players (including offline):\n");
            if (config.getAntiCheatIgnoredPlayers().isEmpty()) sb.append("(none)\n");
            config.getAntiCheatIgnoredPlayers().forEach((identity, name) -> sb.append(name).append(" [").append(identity).append("]\n"));
            sb.append("Kick: ").append(config.getSetting("anticheat_disable_kick", false) ? "OFF" : "ON")
                    .append("; monitor: ").append(config.getSetting("anticheat_log_only", false) ? "ON" : "OFF")
                    .append("; FastPlace: ").append(config.isEnabled("anticheat") && !config.getSetting("anticheat_disable_fastplace", false) ? "ON" : "OFF");
            ctx.getSource().sendSystemMessage(Component.literal(sb.toString().trim()));
            return 1;
        }
        sb.append("Rules:\n");
        List<String> rules = config.getRules();
        if (rules.isEmpty()) sb.append("(none)\n");
        for (int i = 0; i < rules.size(); i++) {
            sb.append(i + 1).append(") ").append(rules.get(i)).append("\n");
        }
        ctx.getSource().sendSystemMessage(Component.literal(sb.toString().trim()));
        return 1;
    }

    private static int executeSettingsSet(CommandContext<CommandSourceStack> ctx) {
        String key = StringArgumentType.getString(ctx, "key");
        boolean value = BoolArgumentType.getBool(ctx, "value");
        return setBooleanSetting(ctx, key, value);
    }

    private static int setBooleanSetting(CommandContext<CommandSourceStack> ctx, String key, boolean value) {

        if (!KNOWN_SETTINGS.containsKey(key) || key.equals("join_message") || key.equals("anti_xray_block")
                || AntiCheatSettings.NUMBERS.containsKey(key) || CombatLogFeature.isNumericSetting(key) || key.startsWith("shop_price_")) {
            ctx.getSource().sendSystemMessage(Component.literal(
                "Unknown setting: " + key + ". Use /dodosmpplugin settings list to see available settings."));
            return 0;
        }

        DodoConfig config = DodoConfig.getInstance();
        config.setSetting(key, value);
        config.save();
        ctx.getSource().sendSystemMessage(Component.literal(
            "Setting '" + settingCommandName(key) + "' set to " + value + "."));
        return 1;
    }

    private static int executeAntiXrayBlock(CommandContext<CommandSourceStack> ctx) {
        Identifier dimension = IdentifierArgument.getId(ctx, "dimension");
        Identifier block = IdentifierArgument.getId(ctx, "block");
        var type = block == null ? java.util.Optional.<net.minecraft.world.level.block.Block>empty() : BuiltInRegistries.BLOCK.getOptional(block);
        if (dimension == null || type.isEmpty() || !type.get().defaultBlockState().isSolidRender() || type.get().defaultBlockState().hasBlockEntity()) {
            ctx.getSource().sendFailure(Component.literal("Use a valid dimension ID and a full opaque block without block entity data."));
            return 0;
        }
        DodoConfig.getInstance().setAntiXrayBlock(dimension.toString(), block.toString());
        DodoConfig.getInstance().save();
        ctx.getSource().sendSuccess(() -> Component.literal("Anti-xray: " + dimension + " -> " + block + ". Loaded chunks refresh automatically."), true);
        return 1;
    }

    private static int executeAddRule(CommandContext<CommandSourceStack> ctx) {
        String rule = StringArgumentType.getString(ctx, "rule");
        if (rule.isBlank()) {
            ctx.getSource().sendFailure(Component.literal("Rule cannot be empty."));
            return 0;
        }
        DodoConfig config = DodoConfig.getInstance();
        int number = config.addRule(rule);
        config.save();
        ctx.getSource().sendSystemMessage(Component.literal("Added rule " + number + ") " + rule));
        return 1;
    }

    private static int executeRemoveRule(CommandContext<CommandSourceStack> ctx) {
        int number = IntegerArgumentType.getInteger(ctx, "rule_number");
        DodoConfig config = DodoConfig.getInstance();
        if (!config.removeRule(number)) {
            ctx.getSource().sendFailure(Component.literal(
                    "No rule with number " + number + ". Use /dodosmpplugin settings list to see rules."));
            return 0;
        }
        config.save();
        ctx.getSource().sendSystemMessage(Component.literal("Removed rule " + number + ". Remaining rules renumbered."));
        return 1;
    }

    private static int executeJoinMessageSet(CommandContext<CommandSourceStack> ctx) {
        String text = StringArgumentType.getString(ctx, "text");
        DodoConfig config = DodoConfig.getInstance();
        config.setJoinMessage(text);
        config.save();
        ctx.getSource().sendSystemMessage(Component.literal(
                text.isBlank() ? "Join message cleared." : "Join message set to: " + text));
        return 1;
    }

    private static String capitalize(String id) {
        if (id == null || id.isEmpty()) return id;
        return id.substring(0, 1).toUpperCase() + id.substring(1).replace("_", " ");
    }
}

package dodo.dodosmpplugin.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.feature.AntiXrayFeature;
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

public class DodoCommand {

    private static final PermissionCheck PERMISSION_CHECK =
            new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER);

    // Teadaolevad seaded koos kirjelduse ja vaikeväärtusega
    private static final Map<String, String> KNOWN_SETTINGS = new LinkedHashMap<>();
    static {
        KNOWN_SETTINGS.put("auto_reload", "Jooksutab /reload automaatselt, kui crafting feature'i toggledatakse");
        KNOWN_SETTINGS.put("join_message", "Mängijale liitumisel saadetav sõnum (tühi tekst lülitab välja)");
        KNOWN_SETTINGS.put("anti_xray_block", "Dimensiooni peiteplokk: settings set anti_xray_block <dimension> <block>");
        KNOWN_SETTINGS.put("anticheat_log_only", "Ainult logib rikkumisi, ei takista tegevusi");
        KNOWN_SETTINGS.put("anticheat_alerts", "Saadab anticheat teavitused ka operaatoritele");
        KNOWN_SETTINGS.put("anticheat_disable_fastbreak", "Lülitab kaevandamiskiiruse kontrolli välja");
        KNOWN_SETTINGS.put("anticheat_disable_fastplace", "Lülitab plokkide paigutamiskiiruse kontrolli välja");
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
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher,
                                CommandBuildContext buildContext,
                                Commands.CommandSelection selection,
                                List<DodoFeature> features) {

        dispatcher.register(
            Commands.literal("dodosmpplugin")
                .requires(source -> PERMISSION_CHECK.check(source.permissions()))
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
                        .executes(DodoCommand::executeSettingsList))
                    .then(Commands.literal("add")
                        .then(Commands.literal("rule")
                            .then(Commands.argument("rule", StringArgumentType.string())
                                .executes(DodoCommand::executeAddRule))))
                    .then(Commands.literal("remove")
                        .then(Commands.literal("rule")
                            .then(Commands.argument("rule_number", IntegerArgumentType.integer(1))
                                .suggests((ctx, b) -> {
                                    int count = DodoConfig.getInstance().getRules().size();
                                    for (int i = 1; i <= count; i++) b.suggest(Integer.toString(i));
                                    return b.buildFuture();
                                })
                                .executes(DodoCommand::executeRemoveRule))))
                    .then(Commands.literal("set")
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
                            .suggests((ctx, b) -> { KNOWN_SETTINGS.keySet().forEach(b::suggest); return b.buildFuture(); })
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
        DodoConfig config = DodoConfig.getInstance();
        StringBuilder sb = new StringBuilder("=== DodoSMP Settings ===\n");
        for (Map.Entry<String, String> entry : KNOWN_SETTINGS.entrySet()) {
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
            sb.append(val ? "[ON]  " : "[OFF] ").append(entry.getKey())
              .append(" — ").append(entry.getValue()).append("\n");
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

        if (!KNOWN_SETTINGS.containsKey(key) || key.equals("join_message") || key.equals("anti_xray_block")) {
            ctx.getSource().sendSystemMessage(Component.literal(
                "Unknown setting: " + key + ". Use /dodosmpplugin settings list to see available settings."));
            return 0;
        }

        DodoConfig config = DodoConfig.getInstance();
        config.setSetting(key, value);
        config.save();
        ctx.getSource().sendSystemMessage(Component.literal(
            "Setting '" + key + "' set to " + value + "."));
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

package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.anticheat.AntiCheat;
import dodo.dodosmpplugin.anticheat.AntiCheatSettings;
import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodosmpPlugin;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

public final class AntiCheatFeature implements DodoFeature {
    public static final String ID = "anticheat";

    @Override public String getId() { return ID; }

    @Override public void register() {
        DodosmpPlugin.LOGGER.info("[DodoSMP] Anticheat tolerant-place-v4: {}ms placement refill, burst={}, fastplace punishment={}, kick at {} points / {}s, kick disabled={}, monitor={}",
                AntiCheatSettings.number(AntiCheatSettings.PLACE_INTERVAL), AntiCheatSettings.number(AntiCheatSettings.PLACE_BURST),
                DodoConfig.getInstance().getSetting("anticheat_fastplace_punish", false),
                AntiCheatSettings.number(AntiCheatSettings.THRESHOLD), AntiCheatSettings.number(AntiCheatSettings.WINDOW), DodoConfig.getInstance().getSetting("anticheat_disable_kick", false),
                DodoConfig.getInstance().getSetting("anticheat_log_only", false));
        if (DodoConfig.getInstance().getSetting("anticheat_log_only", false)) {
            DodosmpPlugin.LOGGER.warn("[DodoSMP] Anticheat MONITOR mode: violations are allowed. Use /dodosmpplugin anticheat enforce to enable prevention.");
        }
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (handler.player instanceof dodo.dodosmpplugin.bot.BotPlayer) return;
            var config = DodoConfig.getInstance();
            boolean changed = config.resolveAntiCheatAlertReceiver(handler.player.getUUID(), handler.player.getGameProfile().name());
            changed |= config.resolveAntiCheatIgnoredPlayer(handler.player.getUUID(), handler.player.getGameProfile().name());
            if (changed) config.save();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> AntiCheat.remove(handler.player));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> AntiCheat.clear());
    }
}

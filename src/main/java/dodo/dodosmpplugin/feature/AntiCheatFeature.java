package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.anticheat.AntiCheat;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

public final class AntiCheatFeature implements DodoFeature {
    public static final String ID = "anticheat";

    @Override public String getId() { return ID; }

    @Override public void register() {
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> AntiCheat.remove(handler.player));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> AntiCheat.clear());
    }
}

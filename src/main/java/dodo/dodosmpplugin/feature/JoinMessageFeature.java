package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;

public class JoinMessageFeature implements DodoFeature {
    @Override
    public String getId() {
        return "join_message";
    }

    @Override
    public void register() {
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            DodoConfig config = DodoConfig.getInstance();
            String message = config.getJoinMessage();
            if (config.isEnabled(getId()) && !message.isBlank()) {
                handler.getPlayer().sendSystemMessage(Component.literal(message));
            }
        });
    }
}

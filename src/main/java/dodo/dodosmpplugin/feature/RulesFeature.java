package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;

import java.util.List;

public class RulesFeature implements DodoFeature {
    @Override
    public String getId() {
        return "rules";
    }

    @Override
    public void register() {
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            DodoConfig config = DodoConfig.getInstance();
            List<String> rules = config.getRules();
            if (!config.isEnabled(getId()) || rules.isEmpty()) return;

            StringBuilder message = new StringBuilder("This server has these rules:\n");
            for (int i = 0; i < rules.size(); i++) {
                message.append("\n").append(i + 1).append(") ").append(rules.get(i));
            }
            handler.getPlayer().sendSystemMessage(Component.literal(message.toString()));
        });
    }
}

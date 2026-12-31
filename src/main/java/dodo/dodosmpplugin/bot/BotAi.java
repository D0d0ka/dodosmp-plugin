package dodo.dodosmpplugin.bot;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Spawn presets: each bot receives its own controller, ready for additional AI modes. */
public enum BotAi {
    IDLE("idle"),
    STUNSLAM_PRACTICE("stunslam_practice");

    private final String id;

    BotAi(String id) { this.id = id; }

    public String id() { return id; }

    public static BotAi byId(String id) {
        for (BotAi ai : values()) if (ai.id.equalsIgnoreCase(id)) return ai;
        return null;
    }

    void install(BotPlayer bot) {
        if (this == STUNSLAM_PRACTICE) {
            bot.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.SHIELD));
            BotController controller = new StunslamPracticeController();
            bot.setController(controller);
            controller.tick(bot);
        } else {
            bot.stopUsingItem();
            bot.setController(BotController.IDLE);
        }
    }
}

package dodo.dodosmpplugin.bot;

/** Server-thread control hook. Future AI can supply inputs without replacing player physics. */
@FunctionalInterface
public interface BotController {
    BotController IDLE = bot -> {};

    void tick(BotPlayer bot);
}

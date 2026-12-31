package dodo.dodosmpplugin.bot;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** A vanilla player whose movement and player ticks are driven by the server, not a client. */
public final class BotPlayer extends ServerPlayer {
    private BotController controller = BotController.IDLE;
    private BotAi ai = BotAi.IDLE;

    public BotPlayer(ServerLevel level, GameProfile profile) {
        super(level.getServer(), level, profile, botInformation());
    }

    private static ClientInformation botInformation() {
        var defaults = ClientInformation.createDefault();
        return new ClientInformation(defaults.language(), defaults.viewDistance(), defaults.chatVisibility(),
                defaults.chatColors(), 0x7f, defaults.mainHand(), false, true, defaults.particleStatus());
    }

    public static BotPlayer create(ServerLevel level, Vec3 position, float yaw, float pitch, String name, GameProfile skin) {
        UUID id = UUID.nameUUIDFromBytes(("DodoSMP:Bot:" + name.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
        GameProfile profile = skin == null ? new GameProfile(id, name) : new GameProfile(id, name, skin.properties());
        BotPlayer bot = new BotPlayer(level, profile);
        BotConnection connection = new BotConnection();
        bot.snapTo(position.x, position.y, position.z, yaw, pitch);
        try {
            level.getServer().getPlayerList().placeNewPlayer(connection, bot, CommonListenerCookie.createInitial(profile, false));
            connection.listener = bot.connection;
            bot.setGameMode(GameType.SURVIVAL);
            bot.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            return bot;
        } catch (RuntimeException exception) {
            if (level.getServer().getPlayerList().getPlayer(id) == bot) level.getServer().getPlayerList().remove(bot);
            throw exception;
        }
    }

    public void setController(BotController controller) {
        this.controller = Objects.requireNonNull(controller);
    }

    public BotAi getAi() { return ai; }

    public void setAi(BotAi ai) {
        this.ai = Objects.requireNonNull(ai);
        ai.install(this);
    }

    @Override public boolean isClientAuthoritative() { return false; }

    @Override public void tick() {
        // A real connection normally runs doTick; this connection is deliberately never network-ticked.
        connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        super.tick();
        if (isAlive()) controller.tick(this);
        doTick();
        level().getChunkSource().move(this);
        connection.resetPosition();
    }
}

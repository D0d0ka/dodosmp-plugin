package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.bot.BotPlayer;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.UserNameToIdResolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerList.class)
public abstract class BotPlayerListMixin {
    // Bot UUIDs must never replace real account UUIDs in the server's username cache.
    @Redirect(method = "placeNewPlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/players/UserNameToIdResolver;add(Lnet/minecraft/server/players/NameAndId;)V"))
    private void dodo$cacheRealPlayers(UserNameToIdResolver resolver, NameAndId profile,
                                      Connection connection, ServerPlayer player, CommonListenerCookie cookie) {
        if (!(player instanceof BotPlayer)) resolver.add(profile);
    }

    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void dodo$skipBotSave(ServerPlayer player, CallbackInfo ci) {
        if (player instanceof BotPlayer) ci.cancel();
    }
}

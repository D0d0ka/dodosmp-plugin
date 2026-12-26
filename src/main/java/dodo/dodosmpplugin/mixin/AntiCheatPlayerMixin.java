package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.anticheat.AntiCheat;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Player.class)
public abstract class AntiCheatPlayerMixin {
    @Inject(method = "attack", at = @At("HEAD"), cancellable = true)
    private void dodo$attack(Entity target, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player && !AntiCheat.attack(player, target)) ci.cancel();
    }
}

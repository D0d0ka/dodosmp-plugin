package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.bot.BotPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Player.class)
public abstract class BotKnockbackMixin {
    @Redirect(method = "causeExtraKnockback", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;setDeltaMovement(Lnet/minecraft/world/phys/Vec3;)V"))
    private void dodo$retainBotImpulse(Entity target, Vec3 previousVelocity) {
        // Vanilla restores ServerPlayer velocity after sending it to the victim's client.
        // Bots have no client: their server physics must keep the computed knockback/pull.
        if (!(target instanceof BotPlayer)) target.setDeltaMovement(previousVelocity);
    }
}

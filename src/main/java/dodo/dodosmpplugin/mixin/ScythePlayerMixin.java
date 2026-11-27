package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.ScytheFeature;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Player.class)
public class ScythePlayerMixin {
    @Redirect(method = "causeExtraKnockback", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;knockback(DDD)V"))
    private void dodoPullExtraKnockback(LivingEntity target, double strength, double x, double z) {
        Player attacker = (Player) (Object) this;
        if (ScytheFeature.isScytheAttack(attacker)) {
            ScytheFeature.pull(target, attacker, strength, x, z);
        } else {
            target.knockback(strength, x, z);
        }
    }
}

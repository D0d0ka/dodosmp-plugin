package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.ScytheFeature;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LivingEntity.class)
public class ScytheLivingEntityMixin {
    @Redirect(method = "hurtServer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;knockback(DDD)V"))
    private void dodoPullOnHit(LivingEntity target, double strength, double x, double z,
                               ServerLevel level, DamageSource source, float damage) {
        // Only direct player melee hits: arrows, thorns and other damage stay vanilla.
        if (source.is(DamageTypes.PLAYER_ATTACK)
                && source.getDirectEntity() instanceof Player player
                && source.getEntity() == player && ScytheFeature.isScytheAttack(player)) {
            ScytheFeature.pull(target, player, strength, x, z);
        } else {
            target.knockback(strength, x, z);
        }
    }
}

package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.ScytheFeature;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LivingEntity.class)
public class ScytheLivingEntityMixin {
    @Redirect(method = "applyItemBlocking", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/damagesource/DamageSource;getSourcePosition()Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 dodoReverseShieldDirection(DamageSource source) {
        Vec3 position = source.getSourcePosition();
        if (position != null && (source.is(DamageTypes.PLAYER_ATTACK) || source.is(DamageTypes.MACE_SMASH))
                && source.getDirectEntity() instanceof Player player
                && source.getEntity() == player && ScytheFeature.reversesShieldDirection(player)) {
            // Reflect the attack origin only for the blocking angle. Vanilla still
            // handles shield delay, damage, durability and effects with the real source.
            Vec3 defender = ((LivingEntity) (Object) this).position();
            return defender.add(defender.subtract(position));
        }
        return position;
    }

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

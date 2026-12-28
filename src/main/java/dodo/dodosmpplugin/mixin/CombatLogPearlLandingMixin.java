package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.CombatLogFeature;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(ThrownEnderpearl.class)
public abstract class CombatLogPearlLandingMixin {
    @ModifyArg(method = "onHit", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/server/level/ServerPlayer;teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/server/level/ServerPlayer;"), index = 0)
    private TeleportTransition dodo$limitPearlLanding(TeleportTransition destination) {
        if (((ThrownEnderpearl) (Object) this).getOwner() instanceof ServerPlayer player) {
            return CombatLogFeature.pearlDestination(player, destination);
        }
        return destination;
    }
}

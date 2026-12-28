package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FishingStasisFeature;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

@Mixin(ServerPlayer.class)
public abstract class FishingStasisTeleportMixin {
    @Inject(method = "teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/server/level/ServerPlayer;", at = @At("HEAD"))
    private void dodo$beforeDimensionChange(TeleportTransition target, CallbackInfoReturnable<ServerPlayer> cir) {
        ServerPlayer player = (ServerPlayer) (Object) this;
        if (target.newLevel() != player.level() && player.fishing != null) FishingStasisFeature.detach(player.fishing, player);
    }

    @Inject(method = "teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/server/level/ServerPlayer;", at = @At("RETURN"))
    private void dodo$afterGateway(TeleportTransition target, CallbackInfoReturnable<ServerPlayer> cir) {
        FishingStasisFeature.checkDeparture((ServerPlayer) (Object) this);
    }

    @Inject(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FFZ)Z", at = @At("RETURN"))
    private void dodo$afterTeleport(ServerLevel level, double x, double y, double z, Set<Relative> relatives,
                                    float yaw, float pitch, boolean camera, CallbackInfoReturnable<Boolean> cir) {
        FishingStasisFeature.checkDeparture((ServerPlayer) (Object) this);
    }
}

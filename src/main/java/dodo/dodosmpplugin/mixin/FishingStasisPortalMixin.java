package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FishingStasisFeature;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Portal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Entity.class)
public abstract class FishingStasisPortalMixin {
    // Only the actual gateway traversal may preserve a same-dimension hook.
    // Do this after vanilla validates the destination, before moving the owner.
    @Inject(method = "handlePortal", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/entity/Entity;teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/world/entity/Entity;"))
    private void dodo$leaveGatewayHook(CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player && player.fishing != null
                && player.portalProcess != null
                && player.portalProcess.isSamePortal((Portal) Blocks.END_GATEWAY)) {
            FishingStasisFeature.detach(player.fishing, player);
        }
    }
}

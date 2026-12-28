package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.CombatLogFeature;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.EnderpearlItem;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EnderpearlItem.class)
public abstract class CombatLogEnderpearlMixin {
    @Inject(method = "use", at = @At("RETURN"))
    private void dodo$refreshCombatOnThrow(Level level, Player player, InteractionHand hand,
                                          CallbackInfoReturnable<InteractionResult> cir) {
        if (player instanceof ServerPlayer serverPlayer && cir.getReturnValue().consumesAction()) {
            CombatLogFeature.onPearlThrown(serverPlayer);
        }
    }
}

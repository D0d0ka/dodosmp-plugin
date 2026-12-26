package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.AntiXrayFeature;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class AntiXrayTrackedEntityMixin {
    @Shadow @Final Entity entity;
    @ModifyExpressionValue(method = "updatePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;broadcastToPlayer(Lnet/minecraft/server/level/ServerPlayer;)Z"))
    private boolean dodo$hideOccludedEntity(boolean vanillaVisible, ServerPlayer player) {
        // Keep vanilla's range test and use the same cheap discovery map as blocks.
        return vanillaVisible && AntiXrayFeature.canSeeEntity(player, entity);
    }
}

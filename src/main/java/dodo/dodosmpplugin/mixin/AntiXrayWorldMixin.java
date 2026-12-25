package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.AntiXrayFeature;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class AntiXrayWorldMixin {
    @Inject(method = "sendBlockUpdated", at = @At("HEAD"))
    private void dodo$invalidateSight(BlockPos pos, BlockState before, BlockState after, int flags, CallbackInfo ci) {
        AntiXrayFeature.worldChanged((ServerLevel) (Object) this, pos, before, after);
    }
}

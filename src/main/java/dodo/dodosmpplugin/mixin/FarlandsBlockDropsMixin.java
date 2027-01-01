package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Block.class)
public abstract class FarlandsBlockDropsMixin {
    @Inject(method = "popResource(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"), cancellable = true)
    private static void dodo$noItems(Level level, BlockPos pos, ItemStack stack, CallbackInfo ci) {
        if (FarlandsFeature.disposable(level, pos)) ci.cancel();
    }
    @Inject(method = "popResourceFromFace", at = @At("HEAD"), cancellable = true)
    private static void dodo$noFaceItems(Level level, BlockPos pos, Direction face, ItemStack stack, CallbackInfo ci) {
        if (FarlandsFeature.disposable(level, pos)) ci.cancel();
    }
    @Inject(method = "popExperience", at = @At("HEAD"), cancellable = true)
    private void dodo$noExperience(ServerLevel level, BlockPos pos, int amount, CallbackInfo ci) {
        if (FarlandsFeature.disposable(level, pos)) ci.cancel();
    }
}

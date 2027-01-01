package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Containers.class)
public abstract class FarlandsContainerDropsMixin {
    @Inject(method = "dropContents(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/Container;)V", at = @At("HEAD"), cancellable = true)
    private static void dodo$noInventoryDrops(Level level, BlockPos pos, Container inventory, CallbackInfo ci) {
        if (FarlandsFeature.disposable(level, pos)) ci.cancel();
    }
    @Inject(method = "dropContents(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/NonNullList;)V", at = @At("HEAD"), cancellable = true)
    private static void dodo$noListDrops(Level level, BlockPos pos, NonNullList<ItemStack> inventory, CallbackInfo ci) {
        if (FarlandsFeature.disposable(level, pos)) ci.cancel();
    }
}

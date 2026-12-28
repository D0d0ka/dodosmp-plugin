package dodo.dodosmpplugin.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dodo.dodosmpplugin.feature.OptimizationFeature;
import net.minecraft.core.NonNullList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BrewingStandBlockEntity.class)
public abstract class OptimizationBrewingStandMixin {
    @Shadow private NonNullList<ItemStack> items;
    @Shadow private boolean[] lastPotionCount;

    @WrapOperation(method = "serverTick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/entity/BrewingStandBlockEntity;getPotionBits()[Z"))
    private static boolean[] dodo$reuseUnchangedBottleBits(BrewingStandBlockEntity stand, Operation<boolean[]> original) {
        // Wrap the call rather than allocate a cancellable injection callback on
        // every tick: that would replace the saved array with another allocation.
        var cache = (OptimizationBrewingStandMixin) (Object) stand;
        boolean[] unchanged = cache.dodo$unchangedBottleBits();
        return unchanged != null ? unchanged : original.call(stand);
    }

    @Unique
    private boolean[] dodo$unchangedBottleBits() {
        if (!OptimizationFeature.reuseBrewingBits() || lastPotionCount == null || lastPotionCount.length != 3) return null;
        // Check the live stacks every tick, including in-place changes by hoppers
        // and menus. Vanilla only reads this array and replaces it on a change.
        for (int slot = 0; slot < 3; slot++) {
            if (lastPotionCount[slot] != !items.get(slot).isEmpty()) return null;
        }
        return lastPotionCount;
    }
}

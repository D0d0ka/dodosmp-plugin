package dodo.dodosmpplugin.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dodo.dodosmpplugin.feature.OptimizationFeature;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Entity.class)
public abstract class OptimizationMovementBlockPosMixin {
    @Unique private BlockPos dodo$movementBlockPos;

    @WrapOperation(method = "getOnPos(F)Lnet/minecraft/core/BlockPos;", at = @At(value = "NEW",
            target = "(III)Lnet/minecraft/core/BlockPos;"))
    private BlockPos dodo$reuseUnsupportedPosition(int x, int y, int z, Operation<BlockPos> original) {
        if (!dodo$canReusePosition()) return original.call(x, y, z);
        if (dodo$matchesPosition(x, y, z)) return dodo$movementBlockPos;
        return dodo$movementBlockPos = original.call(x, y, z);
    }

    @WrapOperation(method = "getOnPos(F)Lnet/minecraft/core/BlockPos;", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/BlockPos;atY(I)Lnet/minecraft/core/BlockPos;"))
    private BlockPos dodo$reuseSupportedPosition(BlockPos support, int y, Operation<BlockPos> original) {
        if (!dodo$canReusePosition()) return original.call(support, y);
        if (dodo$matchesPosition(support.getX(), y, support.getZ())) return dodo$movementBlockPos;
        return dodo$movementBlockPos = original.call(support, y);
    }

    @Unique private boolean dodo$canReusePosition() {
        return !((Entity) (Object) this).level().isClientSide() && OptimizationFeature.cacheMovementBlockPos();
    }

    @Unique private boolean dodo$matchesPosition(int x, int y, int z) {
        // Cache coordinates only. Vanilla still evaluates supporting blocks,
        // fences/walls, movement offsets and fresh block states on every call.
        return dodo$movementBlockPos != null && dodo$movementBlockPos.getX() == x
                && dodo$movementBlockPos.getY() == y && dodo$movementBlockPos.getZ() == z;
    }
}

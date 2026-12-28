package dodo.dodosmpplugin.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dodo.dodosmpplugin.feature.OptimizationFeature;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(HopperBlockEntity.class)
public abstract class OptimizationHopperMixin {
    @Unique private AABB dodo$pickupShape;
    @Unique private AABB dodo$pickupBox;
    @Unique private double dodo$pickupX;
    @Unique private double dodo$pickupY;
    @Unique private double dodo$pickupZ;

    @WrapOperation(method = "getItemsAtAndAbove", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/AABB;move(DDD)Lnet/minecraft/world/phys/AABB;"))
    private static AABB dodo$reusePickupBox(AABB shape, double x, double y, double z,
                                           Operation<AABB> original, Level level, Hopper hopper) {
        if (!OptimizationFeature.cacheHopperBox() || level.isClientSide()
                || hopper.getClass() != HopperBlockEntity.class) return original.call(shape, x, y, z);
        var cache = (OptimizationHopperMixin) (Object) hopper;
        // Cache only immutable geometry, NEVER query results, inventory contents,
        // cooldowns or neighboring containers. The actual entity query still runs.
        if (cache.dodo$pickupBox != null && cache.dodo$pickupShape == shape
                && cache.dodo$pickupX == x && cache.dodo$pickupY == y && cache.dodo$pickupZ == z) {
            return cache.dodo$pickupBox;
        }
        AABB box = original.call(shape, x, y, z);
        cache.dodo$pickupShape = shape;
        cache.dodo$pickupX = x;
        cache.dodo$pickupY = y;
        cache.dodo$pickupZ = z;
        cache.dodo$pickupBox = box;
        return box;
    }
}

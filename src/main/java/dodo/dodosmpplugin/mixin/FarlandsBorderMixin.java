package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Retain configured geometry for commands and generation, remove collision and damage. */
@Mixin(WorldBorder.class)
public abstract class FarlandsBorderMixin {
    @Inject(method = "getCollisionShape", at = @At("HEAD"), cancellable = true)
    private void dodo$noWall(CallbackInfoReturnable<VoxelShape> cir) {
        if (FarlandsFeature.enabled()) cir.setReturnValue(Shapes.empty());
    }
    @Inject(method = "isWithinBounds", at = @At("HEAD"), cancellable = true)
    private void dodo$allowTravel(CallbackInfoReturnable<Boolean> cir) {
        if (FarlandsFeature.enabled()) cir.setReturnValue(true);
    }
    @Inject(method = "getDistanceToBorder(DD)D", at = @At("HEAD"), cancellable = true)
    private void dodo$noDamage(double x, double z, CallbackInfoReturnable<Double> cir) {
        if (FarlandsFeature.enabled()) cir.setReturnValue(WorldBorder.MAX_SIZE);
    }
}

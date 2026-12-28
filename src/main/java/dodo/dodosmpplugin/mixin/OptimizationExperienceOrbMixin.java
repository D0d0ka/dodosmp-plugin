package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.OptimizationFeature;
import net.minecraft.world.entity.ExperienceOrb;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ExperienceOrb.class)
public abstract class OptimizationExperienceOrbMixin {
    @Shadow private int count;
    @Shadow private int health;

    @Inject(method = "canMerge(Lnet/minecraft/world/entity/ExperienceOrb;)Z", at = @At("HEAD"), cancellable = true)
    private void dodo$mergeAcrossGroups(ExperienceOrb other, CallbackInfoReturnable<Boolean> cir) {
        if (!OptimizationFeature.mergeXp()) return;
        var self = (ExperienceOrb) (Object) this;
        var candidate = (OptimizationExperienceOrbMixin) (Object) other;
        // Retain vanilla's radius, scan frequency, per-pickup XP value and Count storage.
        // Only ordinary, equally healthy orbs participate; named/tagged mod or command
        // entities are left alone. No extra world/chunk scans or entity index are needed.
        cir.setReturnValue(self != other && !self.isRemoved() && !other.isRemoved()
                && self.getClass() == ExperienceOrb.class && other.getClass() == ExperienceOrb.class
                && !self.hasCustomName() && !other.hasCustomName()
                && self.getTags().isEmpty() && other.getTags().isEmpty()
                && self.getValue() == other.getValue() && health == candidate.health
                && count > 0 && candidate.count > 0
                && (long) count + candidate.count <= OptimizationFeature.MAX_XP_STACK);
    }

    @Inject(method = "merge", at = @At("HEAD"), cancellable = true)
    private void dodo$boundStack(ExperienceOrb other, CallbackInfo ci) {
        if (!OptimizationFeature.mergeXp()) return;
        // The entire candidate list is selected BEFORE vanilla starts merging it.
        // Recheck the growing total here to enforce the bound and avoid overflow.
        var candidate = (OptimizationExperienceOrbMixin) (Object) other;
        if ((long) count + candidate.count > OptimizationFeature.MAX_XP_STACK) ci.cancel();
    }
}

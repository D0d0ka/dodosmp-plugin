package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FishingStasisFeature;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.FishingHook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
public abstract class FishingStasisSaveMixin {
    @Inject(method = "getEncodeId", at = @At("HEAD"), cancellable = true)
    private void dodo$saveDetachedHook(CallbackInfoReturnable<String> cir) {
        if ((Object) this instanceof FishingHook hook && FishingStasisFeature.detached(hook)) {
            cir.setReturnValue("minecraft:fishing_bobber");
        }
    }
}

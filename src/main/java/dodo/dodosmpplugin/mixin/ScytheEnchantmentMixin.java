package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.ScytheFeature;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Enchantment.class)
public class ScytheEnchantmentMixin {
    @Inject(method = {"canEnchant", "isSupportedItem", "isPrimaryItem"}, at = @At("HEAD"), cancellable = true)
    private void dodoAllowKnockback(ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        Enchantment enchantment = (Enchantment) (Object) this;
        if (ScytheFeature.isScythe(stack) && enchantment.effects().has(EnchantmentEffectComponents.KNOCKBACK)) {
            cir.setReturnValue(true);
        }
    }
}

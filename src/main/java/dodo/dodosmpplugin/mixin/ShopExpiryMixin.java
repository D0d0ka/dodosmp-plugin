package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.ShopFeature;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.PatchedDataComponentMap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Expired stacks become empty whenever vanilla accesses them, including containers and dropped items.
 * Unloaded/offline storage is cleaned on its next access; expiry survives transfers, nesting and restarts.
 * This obligation continues even if the shop is disabled after purchase.
 */
@Mixin(ItemStack.class)
public abstract class ShopExpiryMixin {
    @Shadow @Final private Item item;
    @Shadow @Final private PatchedDataComponentMap components;
    @Shadow private int count;
    @Unique private CustomData dodo$expiryData;
    @Unique private long dodo$expires;

    @Inject(method = "isEmpty", at = @At("RETURN"), cancellable = true)
    private void dodo$expire(CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() || item != Items.ELYTRA) return;
        // Read the backing components directly: ItemStack.get() calls isEmpty().
        CustomData data = components.get(DataComponents.CUSTOM_DATA);
        if (data != dodo$expiryData) {
            dodo$expiryData = data;
            dodo$expires = data == null ? 0 : data.copyTag().getLongOr(ShopFeature.EXPIRY, 0);
        }
        if (dodo$expires > 0 && System.currentTimeMillis() >= dodo$expires) {
            count = 0;
            cir.setReturnValue(true);
        }
    }
}

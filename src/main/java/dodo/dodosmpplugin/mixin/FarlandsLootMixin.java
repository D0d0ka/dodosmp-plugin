package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.List;

/** Includes explosions and silk touch, before loot is evaluated or merged. */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class FarlandsLootMixin {
    @Inject(method = "getDrops", at = @At("HEAD"), cancellable = true)
    private void dodo$noBlockLoot(LootParams.Builder params, CallbackInfoReturnable<List<ItemStack>> cir) {
        var origin = params.getOptionalParameter(LootContextParams.ORIGIN);
        if (origin != null && FarlandsFeature.disposable(params.getLevel(), BlockPos.containing(origin))) cir.setReturnValue(List.of());
    }
}

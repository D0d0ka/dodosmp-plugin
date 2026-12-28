package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.anticheat.AntiCheat;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockItem.class)
public abstract class AntiCheatBlockItemMixin {
    // Validate only after vanilla found a valid placement state. Opening chests,
    // using items, and unsuccessful placement attempts never spend placement time.
    @Inject(method = "place", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/BlockItem;placeBlock(Lnet/minecraft/world/item/context/BlockPlaceContext;Lnet/minecraft/world/level/block/state/BlockState;)Z"),
            cancellable = true)
    private void dodo$placementCadence(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (!(context.getPlayer() instanceof ServerPlayer player) || AntiCheat.canPlace(player)) return;
        if (AntiCheat.correction(player)) {
            AntiCheat.resyncBlock(player, context.getClickedPos());
            AntiCheat.resyncBlock(player, context.getClickedPos().relative(context.getClickedFace().getOpposite()));
            player.containerMenu.sendAllDataToRemote();
        }
        cir.setReturnValue(InteractionResult.FAIL);
    }

    @Inject(method = "place", at = @At("RETURN"))
    private void dodo$placed(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (context.getPlayer() instanceof ServerPlayer player && cir.getReturnValue().consumesAction()) {
            AntiCheat.placed(player);
        }
    }
}

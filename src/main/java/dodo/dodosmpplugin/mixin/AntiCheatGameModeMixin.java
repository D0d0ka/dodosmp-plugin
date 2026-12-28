package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.anticheat.AntiCheat;
import dodo.dodosmpplugin.anticheat.ViolationType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayerGameMode.class)
public abstract class AntiCheatGameModeMixin {
    @Shadow @Final protected ServerPlayer player;
    @Shadow private boolean hasDelayedDestroy;
    @Shadow private BlockPos delayedDestroyPos;
    @Shadow private int delayedTickStart;
    @Shadow private int destroyProgressStart;
    @Shadow private boolean isDestroyingBlock;

    @Inject(method = "tick", at = @At("HEAD"))
    private void dodo$miningTick(CallbackInfo ci) {
        AntiCheat.miningTick(player);
    }

    @Inject(method = "handleBlockBreakAction", at = @At("HEAD"), cancellable = true)
    private void dodo$start(BlockPos pos, ServerboundPlayerActionPacket.Action action,
                            Direction direction, int height, int sequence, CallbackInfo ci) {
        if (!AntiCheat.active(player)) return;
        if (action == ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK) {
            AntiCheat.mining(player).clear();
            hasDelayedDestroy = false;
            return;
        }
        if (!AntiCheat.blockReach(player, pos)) {
            AntiCheat.resyncBlock(player, pos);
            ci.cancel();
            return;
        }
        if (action == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK
                && AntiCheat.check(player, "fastbreak")) {
            var block = player.level().getBlockState(pos);
            hasDelayedDestroy = false;
            AntiCheat.mining(player).start(pos, block);
        }
    }

    @Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true)
    private void dodo$break(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (!AntiCheat.active(player)) return;
        if (!AntiCheat.blockReach(player, pos)) {
            AntiCheat.resyncBlock(player, pos);
            hasDelayedDestroy = false;
            isDestroyingBlock = false;
            AntiCheat.mining(player).clear();
            cir.setReturnValue(false);
            return;
        }
        var mining = AntiCheat.mining(player);
        var block = player.level().getBlockState(pos);
        float speed = block.getDestroyProgress(player, player.level(), pos);
        if (AntiCheat.check(player, "fastbreak") && !mining.ready(pos, block, speed)) {
            // The normal 70%-completion tolerance is not evidence of cheating.
            if (mining.progress(speed) < .7) AntiCheat.violation(player, ViolationType.FASTBREAK, "fast break");
            if (!AntiCheat.enforcing()) return;
            // Vanilla accepts STOP at 70% progress. Wait for actual completion instead
            // of losing a legitimate player's mining action when packets arrive early.
            hasDelayedDestroy = pos.equals(mining.position());
            delayedDestroyPos = pos.immutable();
            delayedTickStart = destroyProgressStart;
            isDestroyingBlock = false;
            AntiCheat.resyncBlock(player, pos);
            cir.setReturnValue(false);
            return;
        }
        if (!AntiCheat.rate(player, AntiCheat.Rate.BREAK, "fastbreak")) {
            hasDelayedDestroy = false;
            isDestroyingBlock = false;
            AntiCheat.resyncBlock(player, pos);
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "destroyBlock", at = @At("RETURN"))
    private void dodo$finished(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && AntiCheat.active(player)) AntiCheat.mining(player).clear();
    }

    @Inject(method = "useItemOn", at = @At("HEAD"), cancellable = true)
    private void dodo$place(ServerPlayer user, Level level, ItemStack stack, InteractionHand hand,
                            BlockHitResult hit, CallbackInfoReturnable<InteractionResult> cir) {
        if (!AntiCheat.active(user) || AntiCheat.useBlock(user, hit)) return;
        if (AntiCheat.correction(user)) {
            AntiCheat.resyncBlock(user, hit.getBlockPos());
            AntiCheat.resyncBlock(user, hit.getBlockPos().relative(hit.getDirection()));
            user.containerMenu.sendAllDataToRemote();
        }
        cir.setReturnValue(InteractionResult.FAIL);
    }
}

package dodo.dodosmpplugin.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dodo.dodosmpplugin.feature.AntiXrayFeature;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(PlayerChunkSender.class)
public abstract class AntiXrayChunkSenderMixin {
    @Shadow private float batchQuota;

    @Inject(method = "collectChunksToSend", at = @At("HEAD"))
    private void dodo$limitMaskingBatch(ChunkMap map, ChunkPos center,
                                       CallbackInfoReturnable<List<LevelChunk>> cir) {
        if (AntiXrayFeature.enabled()) batchQuota = Math.min(batchQuota, 1);
    }

    @ModifyExpressionValue(method = "collectChunksToSend", at = @At(value = "FIELD",
            target = "Lnet/minecraft/server/network/PlayerChunkSender;memoryConnection:Z"))
    private boolean dodo$limitLocalBatchesToo(boolean memoryConnection) {
        return memoryConnection && !AntiXrayFeature.enabled();
    }
}

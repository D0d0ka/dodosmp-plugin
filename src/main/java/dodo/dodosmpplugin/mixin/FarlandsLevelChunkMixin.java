package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.farlands.TransientChunk;
import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(LevelChunk.class)
public abstract class FarlandsLevelChunkMixin {
    @Inject(method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V", at = @At("RETURN"))
    private void dodo$inheritTransientFlag(ServerLevel level, ProtoChunk proto, LevelChunk.PostLoadProcessor processor, CallbackInfo ci) {
        ((TransientChunk) this).dodo$setFarlands(FarlandsFeature.transientChunk(proto));
    }

    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void dodo$trackBlocks(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> cir) {
        FarlandsFeature.changed((LevelChunk) (Object) this, pos, cir.getReturnValue(), state);
    }
}

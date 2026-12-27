package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.antixray.SectionRevision;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelChunkSection.class)
public abstract class AntiXraySectionMixin implements SectionRevision {
    @Unique private long dodo$revision;

    @Override public long dodo$revision() { return dodo$revision; }

    @ModifyReturnValue(method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;", at = @At("RETURN"))
    private BlockState dodo$changed(BlockState previous, int x, int y, int z, BlockState state, boolean lock) {
        if (previous != state) dodo$revision++;
        return previous;
    }

    @Inject(method = "read", at = @At("RETURN"))
    private void dodo$replaced(FriendlyByteBuf buffer, CallbackInfo ci) { dodo$revision++; }
}

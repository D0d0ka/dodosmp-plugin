package dodo.dodosmpplugin.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData$BlockEntityInfo")
public interface AntiXrayBlockEntityInfoAccessor {
    @Accessor("packedXZ")
    int dodo$getPackedXZ();

    @Accessor("y")
    int dodo$getY();
}

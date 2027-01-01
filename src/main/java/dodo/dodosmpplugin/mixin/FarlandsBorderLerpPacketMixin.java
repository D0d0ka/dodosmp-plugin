package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.network.protocol.game.ClientboundSetBorderLerpSizePacket;
import net.minecraft.world.level.border.WorldBorder;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientboundSetBorderLerpSizePacket.class)
public abstract class FarlandsBorderLerpPacketMixin {
    @Shadow @Final @Mutable private double oldSize;
    @Shadow @Final @Mutable private double newSize;
    @Shadow @Final @Mutable private long lerpTime;
    @Inject(method = "<init>(Lnet/minecraft/world/level/border/WorldBorder;)V", at = @At("RETURN"))
    private void dodo$hideWall(WorldBorder border, CallbackInfo ci) {
        if (!FarlandsFeature.enabled()) return;
        oldSize = newSize = WorldBorder.MAX_SIZE;
        lerpTime = 0;
    }
}

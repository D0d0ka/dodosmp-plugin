package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.network.protocol.game.ClientboundSetBorderCenterPacket;
import net.minecraft.world.level.border.WorldBorder;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientboundSetBorderCenterPacket.class)
public abstract class FarlandsBorderCenterPacketMixin {
    @Shadow @Final @Mutable private double newCenterX;
    @Shadow @Final @Mutable private double newCenterZ;
    @Inject(method = "<init>(Lnet/minecraft/world/level/border/WorldBorder;)V", at = @At("RETURN"))
    private void dodo$keepClientBorderCentered(WorldBorder border, CallbackInfo ci) {
        if (FarlandsFeature.enabled()) newCenterX = newCenterZ = 0;
    }
}

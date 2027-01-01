package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.world.level.border.WorldBorder;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientboundInitializeBorderPacket.class)
public abstract class FarlandsBorderPacketMixin {
    @Shadow @Final @Mutable private double oldSize;
    @Shadow @Final @Mutable private double newSize;
    @Shadow @Final @Mutable private double newCenterX;
    @Shadow @Final @Mutable private double newCenterZ;
    @Shadow @Final @Mutable private long lerpTime;
    @Inject(method = "<init>(Lnet/minecraft/world/level/border/WorldBorder;)V", at = @At("RETURN"))
    private void dodo$hideWall(WorldBorder border, CallbackInfo ci) {
        if (!FarlandsFeature.enabled()) return;
        oldSize = newSize = WorldBorder.MAX_SIZE;
        newCenterX = newCenterZ = 0;
        lerpTime = 0;
    }
}

package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.network.protocol.game.ClientboundSetBorderSizePacket;
import net.minecraft.world.level.border.WorldBorder;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientboundSetBorderSizePacket.class)
public abstract class FarlandsBorderSizePacketMixin {
    @Shadow @Final @Mutable private double size;
    @Inject(method = "<init>(Lnet/minecraft/world/level/border/WorldBorder;)V", at = @At("RETURN"))
    private void dodo$hideWall(WorldBorder border, CallbackInfo ci) {
        if (FarlandsFeature.enabled()) size = WorldBorder.MAX_SIZE;
    }
}

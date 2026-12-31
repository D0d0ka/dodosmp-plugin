package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.ShopFeature;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ShopActivityMixin {
    @Shadow public ServerPlayer player;

    // Only deliberate interactions. Keepalive, movement from water and vehicle motion do not count.
    @Inject(method = {"handleUseItem", "handleUseItemOn", "handlePlayerAction", "handleInteract",
            "handleContainerClick", "handleContainerButtonClick", "handlePlaceRecipe", "handleAnimate"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V", shift = At.Shift.AFTER))
    private void dodo$shopActivity(CallbackInfo ci) { ShopFeature.action(player); }
}

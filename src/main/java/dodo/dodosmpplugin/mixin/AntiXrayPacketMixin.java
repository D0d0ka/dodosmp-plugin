package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.AntiXrayFeature;
import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class AntiXrayPacketMixin {
    @Shadow @Final protected MinecraftServer server;
    @Unique private boolean dodo$filtering;

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V",
            at = @At("HEAD"), cancellable = true)
    private void dodo$filterPacket(Packet<?> packet, ChannelFutureListener callback, CallbackInfo ci) {
        if (!((Object) this instanceof ServerGamePacketListenerImpl listener)) return;
        if (AntiXrayFeature.isWorldPacket(packet) && !server.isSameThread()) {
            server.execute(() -> listener.send(packet, callback));
            ci.cancel();
            return;
        }
        if (dodo$filtering) return;
        Packet<?> filtered = AntiXrayFeature.filter(listener.player, packet);
        if (filtered == packet) return;
        ci.cancel();
        if (filtered != null) {
            dodo$filtering = true;
            try {
                listener.send(filtered, callback);
            } finally {
                dodo$filtering = false;
            }
        }
    }
}

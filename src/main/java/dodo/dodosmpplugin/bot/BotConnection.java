package dodo.dodosmpplugin.bot;

import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

import java.net.InetSocketAddress;
import java.net.SocketAddress;

/** A packet sink: bots have no socket and never accumulate outbound packets. */
final class BotConnection extends Connection {
    private boolean connected = true;
    net.minecraft.server.network.ServerGamePacketListenerImpl listener;

    BotConnection() { super(PacketFlow.SERVERBOUND); }

    @Override public boolean isConnected() { return connected; }
    @Override public boolean isConnecting() { return false; }
    @Override public boolean isMemoryConnection() { return true; }
    @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress("127.0.0.1", 0); }
    @Override public String getLoggableAddress(boolean logIps) { return "DodoSMP bot"; }
    @Override public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocol, T listener) {
        if (listener instanceof net.minecraft.server.network.ServerGamePacketListenerImpl gameListener) this.listener = gameListener;
    }
    @Override public void setupOutboundProtocol(ProtocolInfo<?> protocol) {}
    @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
        if (packet instanceof net.minecraft.network.protocol.common.ClientboundDisconnectPacket disconnect)
            disconnect(new DisconnectionDetails(disconnect.reason()));
    }
    @Override public void flushChannel() {}
    @Override public void setReadOnly() {}
    @Override public void handleDisconnection() {} // disconnect() already delivers the lifecycle callback once.
    @Override public void disconnect(DisconnectionDetails details) {
        if (!connected) return;
        connected = false;
        if (listener != null) listener.onDisconnect(details);
    }
}

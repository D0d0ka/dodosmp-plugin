package dodo.dodosmpplugin.antixray;

import dodo.dodosmpplugin.feature.AntiXrayFeature;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.waypoints.Waypoint;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Locator bar positions must follow the same visibility rule as entity tracking. */
final class WaypointVisibility {
    // Operation is package-private in vanilla; a factory packet supplies TRACK.
    private static final ClientboundTrackedWaypointPacket TRACK = ClientboundTrackedWaypointPacket.addWaypointPosition(
            new UUID(0, 0), Waypoint.Icon.NULL, BlockPos.ZERO);
    private final ServerPlayer player;
    private final Map<UUID, ClientboundTrackedWaypointPacket> latest = new HashMap<>();
    private final Set<UUID> shown = new HashSet<>();

    WaypointVisibility(ServerPlayer player) { this.player = player; }

    Packet<?> filter(ClientboundTrackedWaypointPacket packet) {
        UUID id = packet.waypoint().id().left().orElse(null);
        if (id == null) return AntiXrayFeature.enabled() ? null : packet;
        if (((Enum<?>) packet.operation()).name().equals("UNTRACK")) {
            latest.remove(id);
            shown.remove(id);
            return packet;
        }
        latest.put(id, packet);
        if (!visible(id)) return shown.remove(id) ? ClientboundTrackedWaypointPacket.removeWaypoint(id) : null;
        return shown.add(id) ? track(packet) : packet;
    }

    void refresh(Consumer<Packet<?>> send) {
        for (var entry : latest.entrySet()) {
            UUID id = entry.getKey();
            if (visible(id)) {
                if (shown.add(id)) send.accept(track(entry.getValue()));
            } else if (shown.remove(id)) {
                send.accept(ClientboundTrackedWaypointPacket.removeWaypoint(id));
            }
        }
    }

    private boolean visible(UUID id) {
        if (!AntiXrayFeature.enabled()) return true;
        Entity entity = player.level().getEntity(id);
        return entity != null && AntiXrayFeature.canSeeEntity(player, entity);
    }

    private static ClientboundTrackedWaypointPacket track(ClientboundTrackedWaypointPacket packet) {
        return new ClientboundTrackedWaypointPacket(TRACK.operation(), packet.waypoint());
    }
}

package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.antixray.ClientWorldView;
import dodo.dodosmpplugin.antixray.DiscoveryBudget;
import dodo.dodosmpplugin.antixray.SurfaceProfiles;
import dodo.dodosmpplugin.DodosmpPlugin;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

public final class AntiXrayFeature implements DodoFeature {
    public static final String ID = "anti-xray";
    private static final Map<ServerPlayer, ClientWorldView> VIEWS = new IdentityHashMap<>();
    private static final DiscoveryBudget DISCOVERY_BUDGET = new DiscoveryBudget();
    private static int nextPlayer;

    @Override public String getId() { return ID; }

    @Override
    public void register() {
        DodosmpPlugin.LOGGER.info("[DodoSMP] Anti-xray: cached sections + shared surfaces + bulk light packing (v8).");
        // Register even when disabled so the admin toggle also works at runtime.
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> VIEWS.remove(handler.player));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> { VIEWS.clear(); SurfaceProfiles.clear(); dodo.dodosmpplugin.antixray.SectionVisibility.clear(); });
        ServerTickEvents.START_SERVER_TICK.register(server -> resetBudgets());
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            VIEWS.keySet().removeIf(player -> server.getPlayerList().getPlayer(player.getUUID()) != player);
            var views = new ArrayList<>(VIEWS.values());
            if (views.isEmpty()) return;
            long deadline = System.nanoTime() + 3_000_000L;
            for (ClientWorldView view : views) view.prepareTick();
            int start = Math.floorMod(nextPlayer++, views.size());
            for (int i = 0; i < views.size() && System.nanoTime() < deadline; i++) {
                views.get((start + i) % views.size()).refresh(deadline);
            }
        });
    }

    public static void resetBudgets() {
        DISCOVERY_BUDGET.reset(2_000_000L, 64);
    }

    public static DiscoveryBudget discoveryBudget() { return DISCOVERY_BUDGET; }

    public static void worldChanged(ServerLevel level, BlockPos pos, BlockState before, BlockState after) {
        if (FarlandsFeature.disposable(level, pos)) return;
        SurfaceProfiles.changed(level, pos, before, after);
        if (ClientWorldView.traversable(before) != ClientWorldView.traversable(after)) {
            dodo.dodosmpplugin.antixray.SectionVisibility.changed(level, net.minecraft.core.SectionPos.asLong(pos));
        }
        for (ClientWorldView view : VIEWS.values()) {
            if (view.level() == level) view.worldChanged(pos, before, after);
        }
    }

    public static boolean enabled() {
        return DodoConfig.getInstance().isEnabled(ID);
    }

    public static ClientWorldView view(ServerPlayer player) {
        ClientWorldView view = VIEWS.get(player);
        if (view == null || view.level() != player.level()) {
            view = new ClientWorldView(player);
            VIEWS.put(player, view);
        }
        return view;
    }

    public static Packet<?> filter(ServerPlayer player, Packet<?> packet) {
        if (!isWorldPacket(packet)) return packet;
        return view(player).filter(packet);
    }

    public static boolean isWorldPacket(Packet<?> packet) {
        return packet instanceof ClientboundLevelChunkWithLightPacket
                || packet instanceof ClientboundForgetLevelChunkPacket
                || packet instanceof ClientboundBundlePacket
                || packet instanceof ClientboundBlockUpdatePacket
                || packet instanceof ClientboundSectionBlocksUpdatePacket
                || packet instanceof ClientboundBlockEntityDataPacket
                || packet instanceof ClientboundBlockEventPacket
                || packet instanceof ClientboundBlockDestructionPacket
                || packet instanceof ClientboundTrackedWaypointPacket
                || packet instanceof ClientboundLevelEventPacket
                || packet instanceof ClientboundLevelParticlesPacket
                || packet instanceof ClientboundLightUpdatePacket;
    }

    public static boolean canSeeEntity(ServerPlayer player, Entity entity) {
        Entity visibilityTarget = entity;
        LivingEntity indicatorOwner = HealthIndicatorFeature.ownerOf(entity);
        if (indicatorOwner != null) visibilityTarget = indicatorOwner;
        if (indicatorOwner == player) return false;
        if (!enabled() || player == visibilityTarget || player.getCamera() == visibilityTarget
                || player.getRootVehicle() == visibilityTarget.getRootVehicle()) return true;
        if (player.level() != visibilityTarget.level()) return false;
        return view(player).canSeeEntity(visibilityTarget);
    }
}

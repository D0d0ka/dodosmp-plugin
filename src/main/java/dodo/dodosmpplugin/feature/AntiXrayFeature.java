package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.antixray.ClientWorldView;
import dodo.dodosmpplugin.antixray.VisibilityBudget;
import dodo.dodosmpplugin.antixray.PlayerVisibility;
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

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

public final class AntiXrayFeature implements DodoFeature {
    public static final String ID = "anti-xray";
    private static final Map<ServerPlayer, ClientWorldView> VIEWS = new IdentityHashMap<>();
    private static final VisibilityBudget BLOCK_BUDGET = new VisibilityBudget();
    private static final VisibilityBudget ENTITY_BUDGET = new VisibilityBudget();
    private static int nextPlayer;

    @Override public String getId() { return ID; }

    @Override
    public void register() {
        DodosmpPlugin.LOGGER.info("[DodoSMP] Anti-xray: incremental visibility, bounded work and cached lighting (v2).");
        // Register even when disabled so the admin toggle also works at runtime.
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> VIEWS.remove(handler.player));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> VIEWS.clear());
        ServerTickEvents.START_SERVER_TICK.register(server -> resetBudgets());
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            VIEWS.keySet().removeIf(player -> !server.getPlayerList().getPlayers().contains(player));
            var views = new ArrayList<>(VIEWS.values());
            if (views.isEmpty()) return;
            long deadline = System.nanoTime() + 2_000_000L;
            for (ClientWorldView view : views) view.prepareTick();
            int start = Math.floorMod(nextPlayer++, views.size());
            for (int i = 0; i < views.size() && System.nanoTime() < deadline; i++) {
                views.get((start + i) % views.size()).refresh(deadline);
            }
        });
    }

    public static void resetBudgets() {
        // Shared by ALL players, initial packets and background work together.
        BLOCK_BUDGET.reset(1_500_000L, 24_000, 1_024);
        ENTITY_BUDGET.reset(750_000L, 8_000, 512);
    }

    public static VisibilityBudget blockBudget() { return BLOCK_BUDGET; }
    public static VisibilityBudget entityBudget() { return ENTITY_BUDGET; }

    public static void worldChanged(ServerLevel level, BlockPos pos, BlockState before, BlockState after) {
        boolean geometryChanged = !PlayerVisibility.sameOcclusion(before, after);
        for (ClientWorldView view : VIEWS.values()) {
            if (view.level() == level) view.worldChanged(pos, geometryChanged);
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
        if (!enabled() || player == entity || player.getCamera() == entity
                || player.getRootVehicle() == entity.getRootVehicle()) return true;
        if (player.level() != entity.level()) return false;
        return view(player).canSeeEntity(entity);
    }
}

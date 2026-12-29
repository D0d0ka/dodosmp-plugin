package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import dodo.dodosmpplugin.stasis.StasisData;
import dodo.dodosmpplugin.stasis.StasisHook;
import dodo.dodosmpplugin.stasis.StasisMarker;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class FishingStasisFeature implements DodoFeature {
    public static final String ID = "fishing_stasis";
    private static final String BINDING = "dodosmp_stasis_hook";
    private static final Map<UUID, FishingHook> LOADED = new HashMap<>();
    private static final Map<UUID, StasisMarker> MARKERS = new HashMap<>();

    @Override public String getId() { return ID; }
    public static boolean enabled() { return DodoConfig.getInstance().isEnabled(ID); }
    public static boolean detached(FishingHook hook) { return ((StasisHook) hook).dodo$isDetached(); }
    public static StasisData data(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(StasisData.TYPE);
    }

    @Override public void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> { LOADED.clear(); MARKERS.clear(); });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> { LOADED.clear(); MARKERS.clear(); });
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof FishingHook hook) LOADED.put(hook.getUUID(), hook);
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            if (entity instanceof FishingHook hook) {
                LOADED.remove(hook.getUUID(), hook);
                removeMarker(hook);
            }
        });
        // Check before entity ticks, also when the old chunk stopped ticking after a teleport.
        ServerTickEvents.START_SERVER_TICK.register(server -> {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) checkDeparture(player);
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onJoin(handler.player));
    }

    public static void checkDeparture(ServerPlayer player) {
        FishingHook hook = player.fishing;
        if (!enabled() || hook == null || hook.isRemoved()) return;
        if (hook.level() != player.level()) detach(hook, player);
        else if (hook.distanceToSqr(player) > 1024.0) hook.discard();
    }

    public static void detach(FishingHook hook, ServerPlayer owner) {
        if (!enabled() || hook.isRemoved() || !(hook.level() instanceof ServerLevel level)) return;
        // Entity hooks retain normal lifetime rules, including when their owner uses a portal.
        if (hook.getHookedIn() != null) {
            hook.discard();
            return;
        }
        boolean wasDetached = detached(hook);
        ((StasisHook) hook).dodo$setDetached(true);
        if (!wasDetached) {
            // Remove the already-rendered line immediately, including for nearby observers.
            level.getChunkSource().sendToTrackingPlayers(hook, new ClientboundRemoveEntitiesPacket(hook.getId()));
        }
        if (owner.fishing == hook) owner.fishing = null;
        var old = data(level.getServer()).get(hook.getUUID());
        data(level.getServer()).put(new StasisData.Entry(hook.getUUID(), owner.getUUID(), level.dimension(),
                hook.position(), old == null ? StasisData.KEEP : old.release()));
        updateMarker(hook);
    }

    /** Called at the beginning of use, before vanilla reads the player's single fishing field. */
    public static boolean use(ServerPlayer user, InteractionHand hand) {
        if (!enabled()) return false;
        checkDeparture(user);
        ItemStack rod = user.getItemInHand(hand);
        UUID binding = binding(rod);
        FishingHook hook = binding == null ? null : LOADED.get(binding);
        var saved = binding == null ? null : data(user.level().getServer()).get(binding);
        if (saved != null || (hook != null && !hook.isRemoved())) {
            // Preserve all vanilla loot, durability, sounds and game events for the current cast.
            if (saved == null && hook == user.fishing) return false;
            int damage;
            if (saved != null) {
                requestRelease(user.level().getServer(), saved, StasisData.REEL);
                damage = 2;
            } else {
                damage = hook.retrieve(rod);
            }
            rod.hurtAndBreak(damage, user, hand.asEquipmentSlot());
            user.level().playSound(null, user.getX(), user.getY(), user.getZ(),
                    SoundEvents.FISHING_BOBBER_RETRIEVE, SoundSource.NEUTRAL, 1, 1);
            return true;
        }
        // A stale binding is harmless: this rod can cast again. Preserve other custom data.
        writeBinding(rod, null);
        if (user.fishing != null) user.fishing.discard();
        return false;
    }

    public static UUID binding(ItemStack rod) {
        String value = rod.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getStringOr(BINDING, "");
        try { return value.isEmpty() ? null : UUID.fromString(value); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private static void writeBinding(ItemStack rod, UUID hook) {
        var tag = rod.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        if (hook == null) tag.remove(BINDING);
        else tag.putString(BINDING, hook.toString());
        if (tag.isEmpty()) rod.remove(DataComponents.CUSTOM_DATA);
        else rod.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    public static void bindCast(ServerPlayer player, InteractionHand hand) {
        if (enabled() && player.fishing != null && !player.fishing.isRemoved()) {
            writeBinding(player.getItemInHand(hand), player.fishing.getUUID());
        }
    }

    public static void onJoin(ServerPlayer player) {
        if (!enabled()) return;
        var server = player.level().getServer();
        for (var entry : data(server).entries()) {
            if (entry.owner().equals(player.getUUID())) requestRelease(server, entry,
                    entry.release() == StasisData.REEL ? StasisData.REEL : StasisData.REJOIN);
        }
    }

    private static void requestRelease(MinecraftServer server, StasisData.Entry entry, int reason) {
        var pending = entry.releasing(Math.max(reason, entry.release()));
        data(server).put(pending);
        ServerLevel level = server.getLevel(entry.dimension());
        if (level == null) return;
        // Temporary simulation ticket lets saved entities load and the plate/redstone/pearl tick.
        // There is no permanent chunk loader for idle hooks.
        level.getChunkSource().addTicketWithRadius(TicketType.PORTAL, new ChunkPos(BlockPos.containing(entry.position())), 2);
        FishingHook hook = LOADED.get(entry.hook());
        if (hook != null && !hook.isRemoved()) tickDetached(hook);
    }

    /** Returns true when the custom tick should stop (including entity removal). */
    public static boolean tickDetached(FishingHook hook) {
        var level = (ServerLevel) hook.level();
        var store = data(level.getServer());
        var entry = store.get(hook.getUUID());
        if (!enabled() || entry == null) {
            hook.discard();
            return true;
        }
        if (entry.release() != StasisData.KEEP) {
            if (entry.release() == StasisData.REJOIN && onGoldPlate(hook)) {
                store.put(entry.releasing(StasisData.KEEP));
            } else {
                hook.discard();
                return true;
            }
        }
        return false;
    }

    public static void moved(FishingHook hook) {
        var store = data(((ServerLevel) hook.level()).getServer());
        var entry = store.get(hook.getUUID());
        if (entry != null && !entry.position().equals(hook.position())) {
            store.put(new StasisData.Entry(entry.hook(), entry.owner(), entry.dimension(), hook.position(), entry.release()));
        }
        updateMarker(hook);
    }

    public static StasisMarker markerFor(FishingHook hook) { return MARKERS.get(hook.getUUID()); }

    private static void updateMarker(FishingHook hook) {
        if (hook.isRemoved()) return;
        var marker = markerFor(hook);
        if (marker == null || marker.isRemoved()) {
            marker = new StasisMarker(hook);
            if (!((ServerLevel) hook.level()).addFreshEntity(marker)) return;
            MARKERS.put(hook.getUUID(), marker);
        } else {
            marker.follow(hook);
        }
    }

    private static void removeMarker(FishingHook hook) {
        var marker = MARKERS.remove(hook.getUUID());
        if (marker != null && !marker.isRemoved()) marker.discard();
    }

    public static boolean onGoldPlate(FishingHook hook) {
        AABB box = hook.getBoundingBox();
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY - 0.25, box.minZ),
                BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
            if (hook.level().getBlockState(pos).is(Blocks.LIGHT_WEIGHTED_PRESSURE_PLATE)
                    && box.intersects(new AABB(pos.getX() + 0.125, pos.getY(), pos.getZ() + 0.125,
                    pos.getX() + 0.875, pos.getY() + 0.25, pos.getZ() + 0.875))) return true;
        }
        return false;
    }

    public static void removed(FishingHook hook, Entity.RemovalReason reason) {
        removeMarker(hook);
        if (reason.shouldDestroy() && detached(hook) && hook.level() instanceof ServerLevel level) {
            data(level.getServer()).remove(hook.getUUID());
        }
    }
}

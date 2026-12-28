package dodo.dodosmpplugin.feature;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodoFeature;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.portal.TeleportTransition;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;

/** PvP tags are per opponent; switching targets cannot release an earlier opponent. */
public final class CombatLogFeature implements DodoFeature {
    public static final String ID = "combat_log";
    public static final String DURATION = "combat_tag_duration_seconds";
    public static final String MAX_DISTANCE = "combat_max_distance_blocks";
    private static final List<Fight> FIGHTS = new ArrayList<>();
    private static final Map<ServerPlayer, String> DISPLAYED_TIMERS = new HashMap<>();
    private static boolean stopping;

    @Override public String getId() { return ID; }

    @Override public void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> { stopping = false; FIGHTS.clear(); DISPLAYED_TIMERS.clear(); });
        // Clear before shutdown disconnects: a server restart must not kill tagged players.
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> { stopping = true; FIGHTS.clear(); DISPLAYED_TIMERS.clear(); });
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, base, damage, blocked) -> {
            if (damage > 0 && !blocked) onDamage(entity, source, System.nanoTime());
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) remove(player);
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> update(System.nanoTime()));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> disconnect(handler.player, System.nanoTime()));
    }

    public static boolean isNumericSetting(String key) { return DURATION.equals(key) || MAX_DISTANCE.equals(key); }

    public static int number(String key) {
        int fallback = DURATION.equals(key) ? 30 : 0;
        int maximum = DURATION.equals(key) ? 3600 : 1000000;
        return Math.clamp(DodoConfig.getInstance().getNumericSetting(key, fallback),
                DURATION.equals(key) ? 1 : 0, maximum);
    }

    static void onDamage(LivingEntity entity, DamageSource source, long now) {
        if (stopping || !DodoConfig.getInstance().isEnabled(ID)
                || !(entity instanceof ServerPlayer victim)
                || !(source.getEntity() instanceof ServerPlayer attacker)
                || attacker == victim || !eligible(attacker) || !eligible(victim)) return;
        long expires = now + number(DURATION) * 1_000_000_000L;
        for (Fight fight : FIGHTS) {
            if (fight.contains(victim) && fight.contains(attacker)) {
                fight.firstExpires = expires;
                fight.secondExpires = expires;
                updateTimers(now);
                return;
            }
        }
        FIGHTS.add(new Fight(victim, attacker, expires));
        Component message = Component.literal("You are in combat! Logging out will kill you and drop your items. Combat duration: "
                + number(DURATION) + "s.");
        victim.sendSystemMessage(message);
        attacker.sendSystemMessage(message);
        updateTimers(now);
    }

    public static void onPearlThrown(ServerPlayer player) {
        refreshPearl(player, System.nanoTime());
    }

    static void refreshPearl(ServerPlayer player, long now) {
        if (stopping || !tagged(player, now)) return;
        long expires = now + number(DURATION) * 1_000_000_000L;
        for (Fight fight : FIGHTS) {
            if (!fight.contains(player) || fight.expires(player) <= now) continue;
            if (fight.first == player) fight.firstExpires = expires;
            else fight.secondExpires = expires;
        }
        updateTimers(now);
    }

    private static boolean eligible(ServerPlayer player) {
        return player.isAlive() && !player.isRemoved() && !player.isSpectator() && !player.isCreative();
    }

    static boolean tagged(ServerPlayer player, long now) {
        return DodoConfig.getInstance().isEnabled(ID)
                && FIGHTS.stream().anyMatch(f -> f.contains(player) && f.expires(player) > now
                    && eligible(f.first) && eligible(f.second));
    }

    static void disconnect(ServerPlayer player, long now) {
        boolean punish = !stopping && tagged(player, now);
        remove(player);
        if (!punish) return;
        // Return cursor/container contents first; empty inventory prevents duplicate death drops.
        player.closeContainer();
        player.getInventory().dropAll();
        player.setHealth(0);
        player.die(player.damageSources().genericKill());
    }

    private static void remove(ServerPlayer player) {
        FIGHTS.removeIf(f -> f.contains(player));
        if (DISPLAYED_TIMERS.remove(player) != null) player.displayClientMessage(Component.empty(), true);
    }

    private static void updateTimers(long now) {
        Map<ServerPlayer, Long> deadlines = new HashMap<>();
        Map<ServerPlayer, List<String>> opponents = new HashMap<>();
        for (Fight fight : FIGHTS) {
            if (!eligible(fight.first) || !eligible(fight.second)) continue;
            if (fight.firstExpires > now) {
                deadlines.merge(fight.first, fight.firstExpires, Long::max);
                opponents.computeIfAbsent(fight.first, key -> new ArrayList<>()).add(fight.second.getGameProfile().name());
            }
            if (fight.secondExpires > now) {
                deadlines.merge(fight.second, fight.secondExpires, Long::max);
                opponents.computeIfAbsent(fight.second, key -> new ArrayList<>()).add(fight.first.getGameProfile().name());
            }
        }
        DISPLAYED_TIMERS.keySet().removeIf(player -> {
            if (deadlines.containsKey(player)) return false;
            if (!player.isRemoved()) {
                player.displayClientMessage(player.isAlive()
                        ? Component.literal("Combat ended. You can log out safely.").withStyle(ChatFormatting.GREEN)
                        : Component.empty(), true);
            }
            return true;
        });
        deadlines.forEach((player, expires) -> {
            int seconds = (int) ((expires - now + 999_999_999L) / 1_000_000_000L);
            var names = opponents.get(player).stream().sorted().toList();
            String text = "In combat: " + seconds + "s | " + (names.size() == 1 ? "Opponent: " : "Opponents: ")
                    + String.join(", ", names);
            String previous = DISPLAYED_TIMERS.put(player, text);
            if (!text.equals(previous)) {
                player.displayClientMessage(Component.literal(text)
                        .withStyle(ChatFormatting.RED), true);
            }
        });
    }

    static void update(long now) {
        if (stopping || !DodoConfig.getInstance().isEnabled(ID)) {
            FIGHTS.clear();
            updateTimers(now);
            return;
        }
        FIGHTS.removeIf(f -> (f.firstExpires <= now && f.secondExpires <= now) || !eligible(f.first) || !eligible(f.second));
        int distance = number(MAX_DISTANCE);
        for (Fight fight : FIGHTS) {
            if (distance > 0) {
                // Only horizontal separation matters, including the initial long-range allowance.
                double limitSquared = Math.max((double) distance * distance,
                        horizontalDistanceSquared(fight.firstPosition.position, fight.secondPosition.position));
                if (fight.first.level() != fight.second.level()
                        || fight.first.level() != fight.firstPosition.level
                        || fight.second.level() != fight.secondPosition.level
                        || horizontalDistanceSquared(fight.first.position(), fight.second.position()) > limitSquared + 1.0E-6) {
                    if (fight.firstExpires > now) fight.firstPosition.restore(fight.first);
                    if (fight.secondExpires > now) fight.secondPosition.restore(fight.second);
                    continue;
                }
            }
            fight.firstPosition = Position.of(fight.first);
            fight.secondPosition = Position.of(fight.second);
        }
        updateTimers(now);
    }

    /** Adjust only pearl landings; normal movement retains its existing rollback behavior. */
    public static TeleportTransition pearlDestination(ServerPlayer player, TeleportTransition destination) {
        return pearlDestination(player, destination, System.nanoTime());
    }

    static TeleportTransition pearlDestination(ServerPlayer player, TeleportTransition destination, long now) {
        int distance = number(MAX_DISTANCE);
        if (stopping || distance == 0 || !tagged(player, now)) return destination;
        if (destination.newLevel() != player.level()) return stayHere(player, destination);

        Vec3 start = player.position();
        Vec3 target = destination.position();
        double dx = target.x - start.x;
        double dz = target.z - start.z;
        double lengthSquared = dx * dx + dz * dz;
        double fraction = 1.0;
        for (Fight fight : FIGHTS) {
            if (!fight.contains(player) || fight.expires(player) <= now
                    || !eligible(fight.first) || !eligible(fight.second)) continue;
            ServerPlayer opponent = fight.first == player ? fight.second : fight.first;
            if (opponent.level() != player.level()) return stayHere(player, destination);
            double radiusSquared = Math.max((double) distance * distance,
                    horizontalDistanceSquared(fight.firstPosition.position, fight.secondPosition.position));
            if (horizontalDistanceSquared(target, opponent.position()) <= radiusSquared + 1.0E-6) continue;
            if (lengthSquared < 1.0E-10) return stayHere(player, destination);
            double x = start.x - opponent.getX();
            double z = start.z - opponent.getZ();
            double c = x * x + z * z - radiusSquared;
            // An opponent may have moved outside the accepted area during this tick.
            if (c > 1.0E-6) return stayHere(player, destination);
            double b = 2.0 * (x * dx + z * dz);
            double discriminant = Math.max(0.0, b * b - 4.0 * lengthSquared * c);
            double exit = (-b + Math.sqrt(discriminant)) / (2.0 * lengthSquared);
            fraction = Math.min(fraction, Math.clamp(exit, 0.0, 1.0));
        }
        if (fraction >= 1.0) return destination;
        // Keep the landing height: combat has no vertical distance limit.
        Vec3 boundary = new Vec3(start.x + dx * fraction, target.y, start.z + dz * fraction);
        return destination.withPosition(boundary);
    }

    private static TeleportTransition stayHere(ServerPlayer player, TeleportTransition destination) {
        return new TeleportTransition(player.level(), player.position(), destination.deltaMovement(),
                destination.yRot(), destination.xRot(), destination.missingRespawnBlock(), destination.asPassenger(),
                destination.relatives(), destination.postTeleportTransition());
    }

    private static double horizontalDistanceSquared(Vec3 first, Vec3 second) {
        double dx = first.x - second.x;
        double dz = first.z - second.z;
        return dx * dx + dz * dz;
    }

    private record Position(ServerLevel level, Vec3 position) {
        static Position of(ServerPlayer player) { return new Position(player.level(), player.position()); }
        void restore(ServerPlayer player) {
            if (player.level() == level && player.position().distanceToSqr(position) < 1.0E-10) return;
            player.stopRiding();
            player.teleportTo(level, position.x, position.y, position.z, Set.of(), player.getYRot(), player.getXRot(), false);
            player.setDeltaMovement(Vec3.ZERO);
        }
    }

    private static final class Fight {
        final ServerPlayer first, second;
        long firstExpires, secondExpires;
        Position firstPosition, secondPosition;
        Fight(ServerPlayer first, ServerPlayer second, long expires) {
            this.first = first; this.second = second;
            firstExpires = expires; secondExpires = expires;
            firstPosition = Position.of(first); secondPosition = Position.of(second);
        }
        long expires(ServerPlayer player) { return first == player ? firstExpires : secondExpires; }
        boolean contains(ServerPlayer player) { return first == player || second == player; }
    }
}

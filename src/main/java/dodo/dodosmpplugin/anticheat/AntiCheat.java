package dodo.dodosmpplugin.anticheat;

import dodo.dodosmpplugin.DodoConfig;
import dodo.dodosmpplugin.DodosmpPlugin;
import dodo.dodosmpplugin.feature.AntiCheatFeature;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.EnumMap;
import java.util.Map;
import java.util.WeakHashMap;

/** Server-thread-only checks. Vanilla remains responsible for permissions, collisions and inventory validity. */
public final class AntiCheat {
    public enum Rate {
        BREAK(16, 30), ATTACK(12, 24), PACKET(80, 120), MOVE(40, 25), CLIENT_TICK(40, 25),
        INVENTORY(64, 60), VEHICLE(40, 25);
        final double burst, perSecond;
        Rate(double burst, double perSecond) { this.burst = burst; this.perSecond = perSecond; }
    }

    private static final Map<ServerPlayer, State> STATES = new WeakHashMap<>();
    // Separate from movement/combat state: placement is also enforced in creative.
    private static final Map<ServerPlayer, PlacementCadence> PLACEMENTS = new WeakHashMap<>();

    private static final class State {
        final MiningProgress mining = new MiningProgress();
        final EnumMap<Rate, ActionBudget> rates = new EnumMap<>(Rate.class);
        long lastLog = Long.MIN_VALUE;
        int suppressed;
        final WarningWindow warnings = new WarningWindow();
        boolean monitorMode;
        boolean kickIssued;
        final ActionBudget corrections = new ActionBudget(4, 10, System.nanoTime());
        long motionTime = System.nanoTime();
        int motionTick;
        double movementCredit = 3;
        int graceUntil;
        int hoverTicks;
        Vec3 safePosition;
        boolean correctingMovement;
        int airSampleTick;
        double airSampleY;
    }

    private AntiCheat() {}

    public record WarningStatus(int points, int threshold, int windowSeconds, boolean monitor,
                                boolean ignored, Map<ViolationType, Integer> byType) {}

    public static boolean ignored(ServerPlayer player) {
        return player instanceof dodo.dodosmpplugin.bot.BotPlayer
                || DodoConfig.getInstance().isAntiCheatIgnored(player.getUUID(), player.getGameProfile().name());
    }

    /** Read current, unexpired points without creating a player state or granting movement grace. */
    public static WarningStatus warningStatus(ServerPlayer player) {
        boolean ignored = ignored(player);
        if (ignored) remove(player);
        int window = AntiCheatSettings.number(AntiCheatSettings.WINDOW);
        State s = STATES.get(player);
        boolean monitor = !enforcing();
        if (s != null && s.monitorMode != monitor) {
            s.warnings.clear();
            s.monitorMode = monitor;
        }
        long now = System.nanoTime();
        return new WarningStatus(s == null ? 0 : s.warnings.points(now, window * 1_000_000_000L),
                AntiCheatSettings.number(AntiCheatSettings.THRESHOLD), window, monitor, ignored,
                s == null ? Map.of() : s.warnings.byType(now, window * 1_000_000_000L));
    }

    /** Resets only warnings; movement budgets, placement cadence and an issued disconnect remain intact. */
    public static int resetWarnings(ServerPlayer player) {
        int previous = warningStatus(player).points();
        State s = STATES.get(player);
        if (s != null) {
            s.warnings.clear();
            s.lastLog = Long.MIN_VALUE;
            s.suppressed = 0;
        }
        return previous;
    }

    public static boolean active(ServerPlayer player) {
        if (ignored(player)) { remove(player); return false; }
        boolean enabled = DodoConfig.getInstance().isEnabled(AntiCheatFeature.ID) && !player.isSpectator();
        // Creative placement still uses shared log/correction throttles, even
        // though movement and combat checks remain exempt in this game mode.
        if (!enabled) STATES.remove(player);
        return enabled && !player.isCreative();
    }

    private static State state(ServerPlayer player) {
        return STATES.computeIfAbsent(player, p -> {
            State s = new State();
            s.motionTick = p.tickCount;
            s.safePosition = p.position();
            // Loading/teleport acknowledgements are handled by vanilla. New
            // state must not create a free movement bypass at every reconnect.
            s.graceUntil = p.tickCount;
            s.airSampleTick = p.tickCount;
            s.airSampleY = p.getY();
            return s;
        });
    }

    public static boolean check(ServerPlayer player, String group) {
        return active(player) && !DodoConfig.getInstance().getSetting("anticheat_disable_" + group, false);
    }

    /** Returns true when the action must be cancelled. Logs are throttled across all checks per player. */
    public static boolean violation(ServerPlayer player, ViolationType type, String reason) {
        DodoConfig config = DodoConfig.getInstance();
        if (ignored(player)) { remove(player); return false; }
        if (!config.isEnabled(AntiCheatFeature.ID) || player.isSpectator()) return false;
        State s = state(player);
        long now = System.nanoTime();
        boolean monitorMode = !enforcing();
        if (s.monitorMode != monitorMode) {
            s.warnings.clear();
            s.monitorMode = monitorMode;
        }
        int windowSeconds = AntiCheatSettings.number(AntiCheatSettings.WINDOW);
        int threshold = AntiCheatSettings.number(AntiCheatSettings.THRESHOLD);
        // Fast manual clicks and automation can produce the same valid packets.
        // Keep placement prevention, but require explicit opt-in before it can punish.
        int weight = type == ViolationType.FASTPLACE && !config.getSetting("anticheat_fastplace_punish", false)
                ? 0 : AntiCheatSettings.weight(type);
        var update = s.warnings.record(type, weight, now, windowSeconds * 1_000_000_000L,
                AntiCheatSettings.number(AntiCheatSettings.WARNING_INTERVAL) * 1_000_000L);
        if (!update.counted()) {
            s.suppressed = Math.min(Integer.MAX_VALUE - 1, s.suppressed) + 1;
            return !monitorMode;
        }
        String message = "[AntiCheat] " + player.getGameProfile().name() + " (" + player.getUUID()
                + "): " + type.id() + " / " + reason + " (+" + update.added() + ", " + update.points()
                + "/" + threshold + " points in " + windowSeconds + "s) @ "
                + player.level().dimension().identifier() + " " + player.blockPosition().toShortString();
        // Every counted warning reaches selected receivers, independently of console throttling.
        alert(player, message);
        if (s.lastLog == Long.MIN_VALUE || now - s.lastLog >= 5_000_000_000L) {
            DodosmpPlugin.LOGGER.warn("{} [coalesced detections: {}]", message, s.suppressed);
            s.lastLog = now;
            s.suppressed = 0;
        } else s.suppressed++;
        if (!monitorMode && !config.getSetting("anticheat_disable_kick", false)
                && update.added() > 0 && update.points() >= threshold && !s.kickIssued && player.connection != null) {
            s.kickIssued = true;
            String kicked = "[AntiCheat] Kicked " + player.getGameProfile().name() + ": " + update.points()
                    + " points in " + windowSeconds + "s; last check: " + type.id();
            DodosmpPlugin.LOGGER.warn(kicked);
            alert(player, kicked);
            player.connection.disconnect(Component.literal("DodoSMP anticheat: too many warnings ("
                    + update.points() + "/" + threshold + " points in " + windowSeconds + "s). Last: " + type.id()));
        }
        return !monitorMode;
    }

    public static boolean receivesAlerts(ServerPlayer player) {
        DodoConfig config = DodoConfig.getInstance();
        return config.receivesAntiCheatAlerts(player.getUUID(), player.getGameProfile().name())
                || config.getSetting("anticheat_alerts", false)
                && new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)
                    .check(player.createCommandSourceStack().permissions());
    }

    private static void alert(ServerPlayer offender, String message) {
        for (ServerPlayer receiver : offender.level().getServer().getPlayerList().getPlayers()) {
            if (receivesAlerts(receiver)) receiver.sendSystemMessage(Component.literal(message));
        }
    }

    public static boolean rate(ServerPlayer player, Rate rate, String group) {
        if (!check(player, group)) return true;
        long now = System.nanoTime();
        ActionBudget budget = state(player).rates.computeIfAbsent(rate,
                r -> new ActionBudget(r.burst, r.perSecond, now));
        // Legitimate attack-speed attributes can raise the combat budget without
        // rewriting attributes or resetting bucket credit on a weapon swap.
        double cost = rate == Rate.ATTACK ? Math.min(1, rate.perSecond /
                Math.max(rate.perSecond, player.getAttributeValue(Attributes.ATTACK_SPEED) * 2)) : 1;
        ViolationType type = switch (rate) {
            case BREAK -> ViolationType.FASTBREAK;
            case ATTACK -> ViolationType.COMBAT;
            case INVENTORY -> ViolationType.INVENTORY;
            case VEHICLE -> ViolationType.VEHICLE;
            default -> ViolationType.PACKETS;
        };
        return budget.take(cost, now) || !violation(player, type, "rate/" + rate.name().toLowerCase(java.util.Locale.ROOT));
    }

    public static MiningProgress mining(ServerPlayer player) { return state(player).mining; }

    public static boolean enforcing() {
        return !DodoConfig.getInstance().getSetting("anticheat_log_only", false);
    }

    public static boolean correction(ServerPlayer player) {
        return state(player).corrections.take(1, System.nanoTime());
    }

    private static boolean placementEnabled(ServerPlayer player) {
        if (ignored(player)) { remove(player); return false; }
        return DodoConfig.getInstance().isEnabled(AntiCheatFeature.ID) && !player.isSpectator()
                && !DodoConfig.getInstance().getSetting("anticheat_disable_fastplace", false);
    }

    public static boolean canPlace(ServerPlayer player) {
        if (!placementEnabled(player)) {
            PLACEMENTS.remove(player);
            return true;
        }
        PlacementCadence cadence = PLACEMENTS.computeIfAbsent(player, p -> new PlacementCadence());
        long now = System.nanoTime();
        if (cadence.ready(now, AntiCheatSettings.number(AntiCheatSettings.PLACE_INTERVAL),
                AntiCheatSettings.number(AntiCheatSettings.PLACE_BURST))) return true;
        if (!cadence.warnForRejection(now)) return !enforcing();
        return !violation(player, ViolationType.FASTPLACE, "sustained placement budget exceeded");
    }

    public static void placed(ServerPlayer player) {
        if (placementEnabled(player)) {
            PLACEMENTS.computeIfAbsent(player, p -> new PlacementCadence()).placed(System.nanoTime(),
                    AntiCheatSettings.number(AntiCheatSettings.PLACE_INTERVAL), AntiCheatSettings.number(AntiCheatSettings.PLACE_BURST));
        }
    }

    public static void miningTick(ServerPlayer player) {
        if (!check(player, "fastbreak")) return;
        MiningProgress mining = mining(player);
        BlockPos pos = mining.position();
        if (pos != null) {
            var block = player.level().getBlockState(pos);
            mining.tick(block);
        }
    }

    public static boolean blockReach(ServerPlayer player, BlockPos pos) {
        if (!check(player, "reach")) return true;
        // Check before ray traversal: never load remote chunks for a client-selected coordinate.
        if (!player.isWithinBlockInteractionRange(pos, .25)) {
            return !violation(player, ViolationType.REACH, "block reach");
        }
        if (player.level().getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) return false;
        Vec3 center = Vec3.atCenterOf(pos);
        if (visible(player, center, pos)) return true;
        // Face samples allow legitimate mining around slab/stair edges.
        for (Direction face : Direction.values()) {
            if (visible(player, center.add(face.getStepX() * .49,
                    face.getStepY() * .49, face.getStepZ() * .49), pos)) return true;
        }
        return !violation(player, ViolationType.WALL, "block through wall");
    }

    private static boolean visible(ServerPlayer player, Vec3 point, BlockPos target) {
        BlockHitResult hit = player.level().clip(new ClipContext(player.getEyePosition(), point,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(target);
    }

    public static boolean useBlock(ServerPlayer player, BlockHitResult hit) {
        if (!blockReach(player, hit.getBlockPos())) return false;
        if (check(player, "reach")) {
            Vec3 p = hit.getLocation();
            BlockPos pos = hit.getBlockPos();
            if (!Double.isFinite(p.x) || !Double.isFinite(p.y) || !Double.isFinite(p.z)
                    || p.x < pos.getX() - .001 || p.x > pos.getX() + 1.001
                    || p.y < pos.getY() - .001 || p.y > pos.getY() + 1.001
                    || p.z < pos.getZ() - .001 || p.z > pos.getZ() + 1.001) {
                return !violation(player, ViolationType.INVALID_PACKET, "invalid block hit");
            }
        }
        return true; // Actual successful block placement is checked by AntiCheatBlockItemMixin.
    }

    public static boolean attack(ServerPlayer player, Entity target) {
        if (!rate(player, Rate.ATTACK, "combat")) return false;
        if (!check(player, "reach")) return true;
        // Uses the actual held item's AttackRange component, including scythes and spears.
        if (!player.isWithinAttackRange(target.getBoundingBox(), .25)) {
            return !violation(player, ViolationType.REACH, "attack reach");
        }
        if (!player.hasLineOfSight(target)) return !violation(player, ViolationType.WALL, "attack through wall");
        return true;
    }

    public static void resyncBlock(ServerPlayer player, BlockPos pos) {
        if (player.connection == null
                || player.level().getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) return;
        player.connection.send(new ClientboundBlockUpdatePacket(player.level(), pos));
    }

    private static boolean specialMovement(ServerPlayer p) {
        return p.getAbilities().mayfly || p.isPassenger() || p.isFallFlying() || p.isAutoSpinAttack()
                || p.isInWater() || p.isInLava() || p.onClimbable() || p.isSleeping()
                || p.hasEffect(MobEffects.LEVITATION) || p.hasEffect(MobEffects.SLOW_FALLING)
                || p.getAttributeValue(Attributes.GRAVITY) < .02
                || p.noPhysics || !p.isAlive();
    }

    private static boolean unusualSurface(ServerPlayer p) {
        var below = p.level().getBlockState(BlockPos.containing(p.getX(), p.getY() - .5, p.getZ()));
        var inside = p.level().getBlockState(p.blockPosition());
        return below.is(BlockTags.ICE) || below.is(Blocks.SLIME_BLOCK) || below.is(Blocks.HONEY_BLOCK)
                || inside.is(Blocks.COBWEB) || inside.is(Blocks.POWDER_SNOW)
                || inside.is(Blocks.BUBBLE_COLUMN) || inside.is(Blocks.SWEET_BERRY_BUSH);
    }

    private static boolean serverImpulse(ServerPlayer p) {
        // Server velocity is separate from packet-reported position/known movement.
        // Preserve strong knockback and launchers even when no damage was dealt.
        Vec3 velocity = p.getDeltaMovement();
        return velocity.horizontalDistance() > Math.max(.5, p.getAttributeValue(Attributes.MOVEMENT_SPEED) * 4)
                || velocity.y > Math.max(.5, p.getAttributeValue(Attributes.JUMP_STRENGTH) * 1.1);
    }

    /** Ground claims are checked at the packet's destination, including vehicle collision shapes. */
    public static boolean ground(ServerPlayer p, ServerboundMovePlayerPacket packet) {
        if (!packet.isOnGround() || !check(p, "movement") || specialMovement(p)) return packet.isOnGround();
        double x = packet.getX(p.getX()), y = packet.getY(p.getY()), z = packet.getZ(p.getZ());
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || p.position().distanceToSqr(new Vec3(x, y, z)) > 100) return !violation(p, ViolationType.INVALID_PACKET, "invalid ground position");
        AABB destination = p.getBoundingBox().move(x - p.getX(), y - p.getY(), z - p.getZ());
        if (supported(p, destination)) return true;
        // Do not cancel the falling movement: let vanilla accumulate and apply fall damage.
        return !violation(p, ViolationType.GROUND, "unsupported onGround");
    }

    private static boolean supported(ServerPlayer p, AABB box) {
        AABB feet = new AABB(box.minX + .001, box.minY - .08, box.minZ + .001,
                box.maxX - .001, box.minY + .001, box.maxZ - .001);
        return !p.level().noCollision(p, feet);
    }

    public static boolean move(ServerPlayer p, ServerboundMovePlayerPacket packet) {
        if (!rate(p, Rate.MOVE, "packets")) return false;
        if (!check(p, "movement") || !packet.hasPosition()) return true;
        State s = state(p);
        long now = System.nanoTime();
        double ticks = Math.max(Math.max(0, p.tickCount - s.motionTick),
                Math.max(0, now - s.motionTime) / 50_000_000.0);
        s.motionTime = now;
        s.motionTick = p.tickCount;
        double allowance = Math.max(.65, p.getAttributeValue(Attributes.MOVEMENT_SPEED) * 7);
        s.movementCredit = Math.min(Math.max(3, allowance * 4), s.movementCredit + ticks * allowance);
        if (specialMovement(p) || unusualSurface(p) || p.hurtTime > 0 || p.hurtMarked || serverImpulse(p)) {
            s.graceUntil = p.tickCount + 40;
        }
        if (p.tickCount < s.graceUntil) return true;
        if (check(p, "vertical")) {
            double rise = packet.getY(p.getY()) - p.getY();
            double verticalAllowance = Math.max(1.5, Math.max(
                    p.getAttributeValue(Attributes.STEP_HEIGHT) + .5,
                    p.getAttributeValue(Attributes.JUMP_STRENGTH) * 3));
            // Delayed packets may represent more than one physics tick. Current
            // step/jump attributes are read at every packet, including after swaps.
            if (Double.isFinite(rise) && rise > verticalAllowance * Math.clamp(ticks, 1, 20) + .001
                    && violation(p, ViolationType.SPEED, "vertical step/high jump")) return false;
        }
        double dx = packet.getX(p.getX()) - p.getX(), dz = packet.getZ(p.getZ()) - p.getZ();
        if (!Double.isFinite(dx) || !Double.isFinite(dz)) return true; // Vanilla disconnects invalid packets.
        double distance = Math.hypot(dx, dz);
        if (distance > s.movementCredit + 1.0e-5) return !violation(p, ViolationType.SPEED, "horizontal speed");
        s.movementCredit -= distance;
        return true;
    }

    /** Called once per server tick; airborne time never trusts the client's onGround bit. */
    public static void movementTick(ServerPlayer p) {
        if (!check(p, "movement")) return;
        State s = state(p);
        boolean supported = supported(p, p.getBoundingBox());
        if (supported) s.safePosition = p.position();
        if (specialMovement(p) || unusualSurface(p) || supported || p.hurtTime > 0 || p.hurtMarked || serverImpulse(p)
                || p.tickCount < s.graceUntil) {
            s.hoverTicks = 0;
            s.airSampleTick = p.tickCount;
            s.airSampleY = p.getY();
        } else {
            s.hoverTicks++;
            // Evaluate actual downward progress over a window. Tiny oscillating
            // drops must not reset the flight timer on every other packet.
            if (p.tickCount - s.airSampleTick >= 20) {
                if (p.getY() < s.airSampleY - Math.max(.5, p.getAttributeValue(Attributes.GRAVITY) * 6)) s.hoverTicks = 0;
                s.airSampleTick = p.tickCount;
                s.airSampleY = p.getY();
            }
        }
        if (s.hoverTicks > Math.max(80,
                40 + 4 * p.getAttributeValue(Attributes.JUMP_STRENGTH) / p.getAttributeValue(Attributes.GRAVITY))) {
            if (violation(p, ViolationType.FLY, "air hover/fly")) {
                setback(p, s.safePosition);
            }
            s.hoverTicks = 0;
        }
    }

    public static void teleported(ServerPlayer p) {
        State s = STATES.get(p);
        if (s == null) return;
        if (!s.correctingMovement) s.graceUntil = p.tickCount + 40;
        s.hoverTicks = 0;
        s.airSampleTick = p.tickCount;
        s.airSampleY = p.getY();
        s.safePosition = p.position();
        s.mining.clear();
    }

    public static void setback(ServerPlayer player) { setback(player, player.position()); }

    private static void setback(ServerPlayer player, Vec3 position) {
        State s = state(player);
        s.correctingMovement = true;
        try {
            player.connection.teleport(position.x, position.y, position.z, player.getYRot(), player.getXRot());
        } finally {
            s.correctingMovement = false;
        }
    }

    public static void remove(ServerPlayer player) { STATES.remove(player); PLACEMENTS.remove(player); }
    public static void clear() { STATES.clear(); PLACEMENTS.clear(); }
}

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
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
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
        PLACE(8, 16), BREAK(16, 30), ATTACK(12, 24), PACKET(80, 120), MOVE(40, 25), CLIENT_TICK(40, 25),
        INVENTORY(64, 60), VEHICLE(40, 25);
        final double burst, perSecond;
        Rate(double burst, double perSecond) { this.burst = burst; this.perSecond = perSecond; }
    }

    private static final Map<ServerPlayer, State> STATES = new WeakHashMap<>();

    private static final class State {
        final MiningProgress mining = new MiningProgress();
        final EnumMap<Rate, ActionBudget> rates = new EnumMap<>(Rate.class);
        long lastLog = Long.MIN_VALUE;
        int suppressed;
        final ActionBudget corrections = new ActionBudget(4, 10, System.nanoTime());
        long motionTime = System.nanoTime();
        int motionTick;
        double movementCredit = 3;
        int graceUntil;
        int hoverTicks;
        double lastY;
        Vec3 safePosition;
    }

    private AntiCheat() {}

    public static boolean active(ServerPlayer player) {
        boolean active = DodoConfig.getInstance().isEnabled(AntiCheatFeature.ID)
                && !player.isCreative() && !player.isSpectator();
        if (!active) STATES.remove(player);
        return active;
    }

    private static State state(ServerPlayer player) {
        return STATES.computeIfAbsent(player, p -> {
            State s = new State();
            s.motionTick = p.tickCount;
            s.lastY = p.getY();
            s.safePosition = p.position();
            s.graceUntil = p.tickCount + 40;
            return s;
        });
    }

    public static boolean check(ServerPlayer player, String group) {
        return active(player) && !DodoConfig.getInstance().getSetting("anticheat_disable_" + group, false);
    }

    /** Returns true when the action must be cancelled. Logs are throttled across all checks per player. */
    public static boolean violation(ServerPlayer player, String reason) {
        State s = state(player);
        long now = System.nanoTime();
        if (s.lastLog == Long.MIN_VALUE || now - s.lastLog >= 5_000_000_000L) {
            String message = "[AntiCheat] " + player.getGameProfile().name() + " (" + player.getUUID()
                    + "): " + reason + " @ " + player.blockPosition().toShortString()
                    + " [additional flags: " + s.suppressed + "]";
            DodosmpPlugin.LOGGER.warn(message);
            if (DodoConfig.getInstance().getSetting("anticheat_alerts", false)) {
                for (ServerPlayer admin : player.level().getServer().getPlayerList().getPlayers()) {
                    if (new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)
                            .check(admin.createCommandSourceStack().permissions())) {
                        admin.sendSystemMessage(Component.literal(message));
                    }
                }
            }
            s.lastLog = now;
            s.suppressed = 0;
        } else s.suppressed++;
        return !DodoConfig.getInstance().getSetting("anticheat_log_only", false);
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
        return budget.take(cost, now) || !violation(player, "rate/" + rate.name().toLowerCase(java.util.Locale.ROOT));
    }

    public static MiningProgress mining(ServerPlayer player) { return state(player).mining; }

    public static boolean enforcing() {
        return !DodoConfig.getInstance().getSetting("anticheat_log_only", false);
    }

    public static boolean correction(ServerPlayer player) {
        return state(player).corrections.take(1, System.nanoTime());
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
            return !violation(player, "block reach");
        }
        if (!player.level().hasChunkAt(pos)) return false;
        Vec3 center = Vec3.atCenterOf(pos);
        if (visible(player, center, pos)) return true;
        // Face samples allow legitimate mining around slab/stair edges.
        for (Direction face : Direction.values()) {
            if (visible(player, center.add(face.getStepX() * .49,
                    face.getStepY() * .49, face.getStepZ() * .49), pos)) return true;
        }
        return !violation(player, "block through wall");
    }

    private static boolean visible(ServerPlayer player, Vec3 point, BlockPos target) {
        BlockHitResult hit = player.level().clip(new ClipContext(player.getEyePosition(), point,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(target);
    }

    public static boolean useBlock(ServerPlayer player, ItemStack stack, BlockHitResult hit) {
        if (!blockReach(player, hit.getBlockPos())) return false;
        if (check(player, "reach")) {
            Vec3 p = hit.getLocation();
            BlockPos pos = hit.getBlockPos();
            if (!Double.isFinite(p.x) || !Double.isFinite(p.y) || !Double.isFinite(p.z)
                    || p.x < pos.getX() - .001 || p.x > pos.getX() + 1.001
                    || p.y < pos.getY() - .001 || p.y > pos.getY() + 1.001
                    || p.z < pos.getZ() - .001 || p.z > pos.getZ() + 1.001) {
                return !violation(player, "invalid block hit");
            }
        }
        return !(stack.getItem() instanceof BlockItem) || rate(player, Rate.PLACE, "fastplace");
    }

    public static boolean attack(ServerPlayer player, Entity target) {
        if (!rate(player, Rate.ATTACK, "combat")) return false;
        if (!check(player, "reach")) return true;
        // Uses the actual held item's AttackRange component, including scythes and spears.
        if (!player.isWithinAttackRange(target.getBoundingBox(), .25)) {
            return !violation(player, "attack reach");
        }
        if (!player.hasLineOfSight(target)) return !violation(player, "attack through wall");
        return true;
    }

    public static void resyncBlock(ServerPlayer player, BlockPos pos) {
        if (player.connection == null || !player.level().hasChunkAt(pos)) return;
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
                || p.position().distanceToSqr(new Vec3(x, y, z)) > 100) return !violation(p, "invalid ground position");
        AABB destination = p.getBoundingBox().move(x - p.getX(), y - p.getY(), z - p.getZ());
        if (supported(p, destination)) return true;
        // Do not cancel the falling movement: let vanilla accumulate and apply fall damage.
        return !violation(p, "unsupported onGround");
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
                    && violation(p, "vertical step/high jump")) return false;
        }
        double dx = packet.getX(p.getX()) - p.getX(), dz = packet.getZ(p.getZ()) - p.getZ();
        if (!Double.isFinite(dx) || !Double.isFinite(dz)) return true; // Vanilla disconnects invalid packets.
        double distance = Math.hypot(dx, dz);
        if (distance > s.movementCredit + 1.0e-5) return !violation(p, "horizontal speed");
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
                || p.tickCount < s.graceUntil || p.getY() - s.lastY < -.04) {
            s.hoverTicks = 0;
        } else if (++s.hoverTicks > Math.max(80,
                40 + 4 * p.getAttributeValue(Attributes.JUMP_STRENGTH) / p.getAttributeValue(Attributes.GRAVITY))) {
            if (violation(p, "air hover/fly")) {
                Vec3 safe = s.safePosition;
                p.connection.teleport(safe.x, safe.y, safe.z, p.getYRot(), p.getXRot());
            }
            s.hoverTicks = 0;
        }
        s.lastY = p.getY();
    }

    public static void teleported(ServerPlayer p) {
        State s = STATES.get(p);
        if (s == null) return;
        s.graceUntil = p.tickCount + 40;
        s.hoverTicks = 0;
        s.safePosition = p.position();
        s.lastY = p.getY();
        s.mining.clear();
    }

    public static void remove(ServerPlayer player) { STATES.remove(player); }
    public static void clear() { STATES.clear(); }
}

package dodo.dodosmpplugin.anticheat;

import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Additional validation of untrusted input, using current server-approved state. */
public final class PacketChecks {
    private PacketChecks() {}

    public static boolean rotation(ServerPlayer player, ServerboundMovePlayerPacket packet) {
        if (!AntiCheat.check(player, "rotation") || !packet.hasRotation()) return true;
        float yaw = packet.getYRot(player.getYRot()), pitch = packet.getXRot(player.getXRot());
        // Yaw may legitimately accumulate past 360 degrees. Pitch has a physical camera limit.
        return (Float.isFinite(yaw) && Float.isFinite(pitch) && Math.abs(pitch) <= 90.001f)
                || !AntiCheat.violation(player, ViolationType.ROTATION, "invalid rotation");
    }

    public static boolean abilities(ServerPlayer player, boolean flying) {
        return !AntiCheat.check(player, "abilities") || !flying || player.getAbilities().mayfly
                || !AntiCheat.violation(player, ViolationType.ABILITIES, "unauthorized flight ability");
    }

    public static boolean vehicle(ServerPlayer player, ServerboundMoveVehiclePacket packet) {
        if (!AntiCheat.check(player, "vehicle")) return true;
        if (!finite(packet.position()) || !Float.isFinite(packet.yRot()) || !Float.isFinite(packet.xRot())) {
            return !AntiCheat.violation(player, ViolationType.VEHICLE, "invalid vehicle movement");
        }
        // Vehicle physics, ownership, collisions and speed are still checked by vanilla.
        // A separate bucket prevents vehicle movement from evading player-packet limits.
        return AntiCheat.rate(player, AntiCheat.Rate.VEHICLE, "vehicle");
    }

    public static boolean entityPacket(ServerPlayer player, ServerboundInteractPacket packet) {
        if (!AntiCheat.check(player, "interactions")) return true;
        Entity target = packet.getTarget(player.level());
        if (target == null) return true; // Despawning entities and lag are normal.
        class Interaction implements ServerboundInteractPacket.Handler {
            boolean allowed = true;
            @Override public void onAttack() {} // Melee has its own attribute-aware checks.
            @Override public void onInteraction(InteractionHand hand) {
                allowed = entityInteraction(player, target, null);
            }
            @Override public void onInteraction(InteractionHand hand, Vec3 point) {
                allowed = entityInteraction(player, target, point);
            }
        }
        Interaction interaction = new Interaction();
        packet.dispatch(interaction);
        return interaction.allowed;
    }

    public static boolean entityInteraction(ServerPlayer player, Entity target, Vec3 localHit) {
        if (!AntiCheat.check(player, "interactions")) return true;
        AABB box = target.getBoundingBox();
        if (target.level() != player.level() || !player.isWithinEntityInteractionRange(target, .25)) {
            return !AntiCheat.violation(player, ViolationType.REACH, "entity interaction reach");
        }
        // interactAt is relative to the entity's origin, not its center or the player's eye.
        if (localHit != null && (!finite(localHit) || !box.inflate(.25).contains(target.position().add(localHit)))) {
            return !AntiCheat.violation(player, ViolationType.INVALID_PACKET, "invalid entity interaction point");
        }
        Vec3 eye = player.getEyePosition();
        Vec3 nearest = new Vec3(Math.clamp(eye.x, box.minX, box.maxX),
                Math.clamp(eye.y, box.minY, box.maxY), Math.clamp(eye.z, box.minZ, box.maxZ));
        // Multiple samples preserve interactions with partly visible entities behind low walls.
        if (clear(player, eye, nearest) || clear(player, eye, box.getCenter())
                || clear(player, eye, target.getEyePosition())) return true;
        return !AntiCheat.violation(player, ViolationType.WALL, "entity interaction through wall");
    }

    private static boolean clear(ServerPlayer player, Vec3 eye, Vec3 point) {
        var hit = player.level().clip(new ClipContext(eye, point, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.MISS || eye.distanceTo(hit.getLocation()) + .01 >= eye.distanceTo(point);
    }

    public static boolean inventory(ServerPlayer player, ServerboundContainerClickPacket packet) {
        if (!AntiCheat.check(player, "inventory")) return true;
        AbstractContainerMenu menu = player.containerMenu;
        // Old menu/state IDs are legitimate during network delay; let vanilla resync them.
        if (packet.containerId() != menu.containerId) return true;
        if (!menu.isValidSlotIndex(packet.slotNum())) return !AntiCheat.violation(player, ViolationType.INVENTORY, "invalid inventory slot");
        int button = packet.buttonNum();
        boolean validButton = switch (packet.clickType()) {
            case PICKUP, QUICK_MOVE, THROW, PICKUP_ALL -> button == 0 || button == 1;
            case SWAP -> (button >= 0 && button <= 8) || button == 40;
            case CLONE -> button == 2;
            case QUICK_CRAFT -> button >= 0 && button <= 10 && (button & 3) <= 2
                    && AbstractContainerMenu.isValidQuickcraftType(button >> 2, player);
        };
        if (!validButton) return !AntiCheat.violation(player, ViolationType.INVENTORY, "invalid inventory button");
        for (int slot : packet.changedSlots().keySet()) {
            if (slot < 0 || slot >= menu.slots.size()) {
                return !AntiCheat.violation(player, ViolationType.INVENTORY, "invalid inventory prediction slot");
            }
        }
        return AntiCheat.rate(player, AntiCheat.Rate.INVENTORY, "inventory");
    }

    private static boolean finite(Vec3 p) {
        return Double.isFinite(p.x) && Double.isFinite(p.y) && Double.isFinite(p.z);
    }
}

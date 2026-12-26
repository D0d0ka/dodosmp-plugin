package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.anticheat.AntiCheat;
import dodo.dodosmpplugin.anticheat.PacketChecks;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerAbilitiesPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class AntiCheatPacketMixin {
    // All packet hooks run AFTER vanilla's server-thread handoff.
    private static final String THREAD_CHECK = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V";

    @Shadow public ServerPlayer player;
    @Shadow private net.minecraft.world.phys.Vec3 awaitingPositionFromClient;

    @Inject(method = "handleMovePlayer", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$move(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        if (!AntiCheat.active(player)) return;
        if (!PacketChecks.rotation(player, packet)) {
            player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
            ci.cancel();
            return;
        }
        if (awaitingPositionFromClient != null) return;
        if (!AntiCheat.move(player, packet)) {
            player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
            ci.cancel();
        }
    }

    @Redirect(method = "handleMovePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/game/ServerboundMovePlayerPacket;isOnGround()Z"))
    private boolean dodo$ground(ServerboundMovePlayerPacket packet) {
        return AntiCheat.ground(player, packet);
    }

    @Inject(method = "handleAnimate",
            at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$packetLimit(CallbackInfo ci) {
        if (!AntiCheat.rate(player, AntiCheat.Rate.PACKET, "packets")) ci.cancel();
    }

    @Inject(method = "handleInteract", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$entity(ServerboundInteractPacket packet, CallbackInfo ci) {
        if (AntiCheat.rate(player, AntiCheat.Rate.PACKET, "packets") && PacketChecks.entityPacket(player, packet)) return;
        if (AntiCheat.correction(player)) player.containerMenu.sendAllDataToRemote();
        ci.cancel();
    }

    @Inject(method = "handlePlayerAbilities", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$abilities(ServerboundPlayerAbilitiesPacket packet, CallbackInfo ci) {
        if (AntiCheat.rate(player, AntiCheat.Rate.PACKET, "packets") && PacketChecks.abilities(player, packet.isFlying())) return;
        if (AntiCheat.correction(player)) player.onUpdateAbilities();
        ci.cancel();
    }

    @Inject(method = "handleMoveVehicle", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$vehicle(ServerboundMoveVehiclePacket packet, CallbackInfo ci) {
        if (PacketChecks.vehicle(player, packet)) return;
        var vehicle = player.getRootVehicle();
        if (vehicle != player && AntiCheat.correction(player)) {
            player.connection.send(ClientboundMoveVehiclePacket.fromEntity(vehicle));
        }
        ci.cancel();
    }

    @Inject(method = "handleUseItemOn", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$useBlock(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (AntiCheat.rate(player, AntiCheat.Rate.PACKET, "packets")) return;
        player.connection.ackBlockChangesUpTo(packet.getSequence());
        if (AntiCheat.correction(player)) {
            var hit = packet.getHitResult();
            AntiCheat.resyncBlock(player, hit.getBlockPos());
            AntiCheat.resyncBlock(player, hit.getBlockPos().relative(hit.getDirection()));
            player.containerMenu.sendAllDataToRemote();
        }
        ci.cancel();
    }

    @Inject(method = "handleUseItem", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$useItem(ServerboundUseItemPacket packet, CallbackInfo ci) {
        if (AntiCheat.rate(player, AntiCheat.Rate.PACKET, "packets")) return;
        player.connection.ackBlockChangesUpTo(packet.getSequence());
        if (AntiCheat.correction(player)) player.containerMenu.sendAllDataToRemote();
        ci.cancel();
    }

    @Inject(method = "handlePlayerAction", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$action(ServerboundPlayerActionPacket packet, CallbackInfo ci) {
        if (AntiCheat.rate(player, AntiCheat.Rate.PACKET, "packets")) return;
        player.connection.ackBlockChangesUpTo(packet.getSequence());
        if (AntiCheat.correction(player)) {
            AntiCheat.resyncBlock(player, packet.getPos());
            player.containerMenu.sendAllDataToRemote();
        }
        ci.cancel();
    }

    @Inject(method = "handleContainerClick", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$inventory(ServerboundContainerClickPacket packet, CallbackInfo ci) {
        if (AntiCheat.rate(player, AntiCheat.Rate.PACKET, "packets") && PacketChecks.inventory(player, packet)) return;
        if (AntiCheat.correction(player)) player.containerMenu.sendAllDataToRemote();
        ci.cancel();
    }

    @Inject(method = {"handlePlaceRecipe", "handleContainerButtonClick"},
            at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$menuAction(CallbackInfo ci) {
        if (AntiCheat.rate(player, AntiCheat.Rate.PACKET, "packets")
                && AntiCheat.rate(player, AntiCheat.Rate.INVENTORY, "inventory")) return;
        if (AntiCheat.correction(player)) player.containerMenu.sendAllDataToRemote();
        ci.cancel();
    }

    @Inject(method = "handleClientTickEnd", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void dodo$timer(CallbackInfo ci) {
        if (!AntiCheat.rate(player, AntiCheat.Rate.CLIENT_TICK, "packets")) ci.cancel();
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void dodo$hover(CallbackInfo ci) {
        if (awaitingPositionFromClient == null) AntiCheat.movementTick(player);
    }

    @Inject(method = "teleport(Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V", at = @At("TAIL"))
    private void dodo$teleport(CallbackInfo ci) {
        AntiCheat.teleported(player);
    }
}

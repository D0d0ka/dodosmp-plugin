package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FishingStasisFeature;
import dodo.dodosmpplugin.stasis.StasisHook;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FishingHook.class)
public abstract class FishingStasisHookMixin extends Projectile implements StasisHook {
    @Unique private boolean dodo$detached;

    protected FishingStasisHookMixin(EntityType<? extends Projectile> type, Level level) { super(type, level); }
    @Override public boolean dodo$isDetached() { return dodo$detached; }
    @Override public void dodo$setDetached(boolean detached) { dodo$detached = detached; }

    @Override public boolean broadcastToPlayer(ServerPlayer player) {
        // Vanilla clients always draw a line for a visible fishing hook with an owner.
        // Detached hooks keep their server physics but never re-enter client tracking.
        return !dodo$detached && super.broadcastToPlayer(player);
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void dodo$persistentTick(CallbackInfo ci) {
        if (level().isClientSide()) return;
        FishingHook self = (FishingHook) (Object) this;
        if (!dodo$detached && getOwner() instanceof ServerPlayer owner) FishingStasisFeature.checkDeparture(owner);
        if (!dodo$detached) return;
        ci.cancel();
        if (FishingStasisFeature.tickDetached(self)) return;
        // Detached hooks keep collision and pressure-plate behavior without owner, rod or life checks.
        // They do not generate fishing loot and do not pull hooked entities from far away.
        super.tick();
        if (isRemoved()) return;
        if (isInWater()) {
            double surface = blockPosition().getY() + level().getFluidState(blockPosition()).getHeight(level(), blockPosition());
            setDeltaMovement(getDeltaMovement().scale(0.9).add(0, (surface - getY() - 0.1) * 0.1, 0));
        } else if (!onGround()) {
            setDeltaMovement(getDeltaMovement().add(0, -0.03, 0));
        }
        move(MoverType.SELF, getDeltaMovement());
        applyEffectsFromBlocks();
        setDeltaMovement(getDeltaMovement().scale(0.92));
        FishingStasisFeature.moved(self);
    }

    @Inject(method = "updateOwnerInfo", at = @At("HEAD"), cancellable = true)
    private void dodo$keepOtherRods(FishingHook next, CallbackInfo ci) {
        FishingHook self = (FishingHook) (Object) this;
        if (!level().isClientSide() && (dodo$detached || (next == null
                && getOwner() instanceof Player player && player.fishing != self))) ci.cancel();
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void dodo$save(ValueOutput output, CallbackInfo ci) {
        if (dodo$detached) {
            super.addAdditionalSaveData(output);
            output.putBoolean("dodosmp_stasis_detached", true);
        }
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void dodo$load(ValueInput input, CallbackInfo ci) {
        dodo$detached = input.getBooleanOr("dodosmp_stasis_detached", false);
        if (dodo$detached) super.readAdditionalSaveData(input);
    }

    @Inject(method = "remove", at = @At("HEAD"))
    private void dodo$remove(Entity.RemovalReason reason, CallbackInfo ci) {
        FishingStasisFeature.removed((FishingHook) (Object) this, reason);
    }
}

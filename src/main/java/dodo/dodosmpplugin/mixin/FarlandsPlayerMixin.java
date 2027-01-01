package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.farlands.FarlandsPlayer;
import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class FarlandsPlayerMixin implements FarlandsPlayer {
    @Unique private boolean dodo$leftInFarlands;
    @Override public boolean dodo$leftInFarlands() { return dodo$leftInFarlands; }
    @Override public void dodo$setLeftInFarlands(boolean value) { dodo$leftInFarlands = value; }

    @Inject(method = "readAdditionalSaveData", at = @At("RETURN"))
    private void dodo$readLogoutLocation(ValueInput input, CallbackInfo ci) {
        dodo$leftInFarlands = input.getBooleanOr("dodosmp_farlands_logout", false);
    }

    @Inject(method = "addAdditionalSaveData", at = @At("RETURN"))
    private void dodo$saveLogoutLocation(ValueOutput output, CallbackInfo ci) {
        var player = (ServerPlayer) (Object) this;
        output.putBoolean("dodosmp_farlands_logout", FarlandsFeature.disposable(player.level(), player.blockPosition()));
    }
}

package dodo.dodosmpplugin.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dodo.dodosmpplugin.command.PregenerationCommand;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MinecraftServer.class)
public class PregenerationServerMixin {
    @ModifyExpressionValue(method = "tickServer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;pauseWhenEmptySeconds()I"))
    private int dodo$keepPregenerationRunningWhenEmpty(int original) {
        return PregenerationCommand.keepsServerAwake((MinecraftServer) (Object) this) ? 0 : original;
    }
}

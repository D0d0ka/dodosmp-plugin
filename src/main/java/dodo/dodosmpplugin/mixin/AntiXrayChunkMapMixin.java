package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.AntiXrayFeature;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkMap.class)
public abstract class AntiXrayChunkMapMixin {
    @Shadow @Final private Int2ObjectMap<?> entityMap;
    @Shadow @Final ServerLevel level;
    @Unique private boolean dodo$wasEnabled;

    @Inject(method = "tick()V", at = @At("HEAD"))
    private void dodo$refreshEntityVisibility(CallbackInfo ci) {
        boolean enabled = AntiXrayFeature.enabled();
        // Recheck stationary entities in five staggered groups (up to 250 ms),
        // rather than raycasting every entity/player pair every server tick.
        if (enabled || dodo$wasEnabled) {
            for (var entry : entityMap.int2ObjectEntrySet()) {
                if (!enabled || Math.floorMod(entry.getIntKey(), 5) == Math.floorMod(level.getGameTime(), 5)) {
                    ((AntiXrayTrackedEntityAccessor) entry.getValue()).dodo$updatePlayers(level.players());
                }
            }
        }
        dodo$wasEnabled = enabled;
    }
}

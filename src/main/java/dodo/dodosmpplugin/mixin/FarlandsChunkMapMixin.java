package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.farlands.TransientChunk;
import dodo.dodosmpplugin.feature.FarlandsFeature;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.concurrent.CompletableFuture;

@Mixin(ChunkMap.class)
public abstract class FarlandsChunkMapMixin {
    @Shadow @Final private ServerLevel level;

    @Inject(method = "scheduleChunkLoad", at = @At("HEAD"), cancellable = true)
    private void dodo$regenerate(ChunkPos pos, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!FarlandsFeature.enabled() || !FarlandsFeature.outside(level.getWorldBorder(), pos)) return;
        // This hook runs on generation workers. Vanilla's createEmptyChunk also
        // writes chunkTypeCache, which is owned by the server thread. Disposable
        // chunks never enter region storage, so they need no disk-type cache entry.
        ChunkAccess chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
        ((TransientChunk) chunk).dodo$setFarlands(true);
        cir.setReturnValue(CompletableFuture.completedFuture(chunk));
    }

    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void dodo$neverSaveTerrain(ChunkAccess chunk, CallbackInfoReturnable<Boolean> cir) {
        if (FarlandsFeature.transientChunk(chunk)) {
            chunk.tryMarkSaved();
            cir.setReturnValue(false);
        }
    }
}

package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.feature.FarlandsFeature;
import dodo.dodosmpplugin.farlands.FarlandsTerrain;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.concurrent.CompletableFuture;

@Mixin(ChunkStatusTasks.class)
public abstract class FarlandsGenerationMixin {
    @Inject(method = "generateBiomes", at = @At("HEAD"), cancellable = true)
    private static void dodo$constantBiome(WorldGenContext context, ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!FarlandsFeature.transientChunk(chunk)) return;
        var level = context.level();
        var layer = FarlandsTerrain.layer(level.getWorldBorder(), chunk.getPos());
        var key = level.dimension().equals(Level.NETHER) ? Biomes.NETHER_WASTES
                : level.dimension().equals(Level.END) ? Biomes.THE_END
                : layer == FarlandsTerrain.Layer.SIDEWAYS ? Biomes.SWAMP
                : layer == FarlandsTerrain.Layer.TERRACES ? Biomes.SAVANNA : Biomes.PLAINS;
        var biome = level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(key);
        chunk.fillBiomesFromNoise((x, y, z, sampler) -> biome, level.getChunkSource().randomState().sampler());
        cir.setReturnValue(CompletableFuture.completedFuture(chunk));
    }
    @Inject(method = {"generateStructureStarts", "generateStructureReferences", "generateSurface",
            "generateCarvers", "generateFeatures", "generateSpawn"}, at = @At("HEAD"), cancellable = true)
    private static void dodo$skipExpensiveGeneration(WorldGenContext context, ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (FarlandsFeature.transientChunk(chunk)) cir.setReturnValue(CompletableFuture.completedFuture(chunk));
    }

    @Inject(method = "generateNoise", at = @At("HEAD"), cancellable = true)
    private static void dodo$cheapTerrain(WorldGenContext context, ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (!FarlandsFeature.transientChunk(chunk)) return;
        FarlandsFeature.generate(context.level(), chunk);
        cir.setReturnValue(CompletableFuture.completedFuture(chunk));
    }
}

package dodo.dodosmpplugin.mixin;

import dodo.dodosmpplugin.farlands.TransientChunk;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ChunkAccess.class)
public abstract class FarlandsChunkMixin implements TransientChunk {
    @Unique private boolean dodo$farlands;
    @Override public boolean dodo$isFarlands() { return dodo$farlands; }
    @Override public void dodo$setFarlands(boolean value) { dodo$farlands = value; }
}

package dodo.dodosmpplugin.farlands;

/** Lifetime flag: once transient, a chunk must never be saved, even after a toggle. */
public interface TransientChunk {
    boolean dodo$isFarlands();
    void dodo$setFarlands(boolean value);
}

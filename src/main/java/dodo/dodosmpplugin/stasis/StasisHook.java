package dodo.dodosmpplugin.stasis;

/** State belongs to the hook, never to Player.fishing (which is only the current cast). */
public interface StasisHook {
    boolean dodo$isDetached();
    void dodo$setDetached(boolean detached);
}

package dodo.dodosmpplugin.antixray;

/** Monotonic mutation stamp for safe reuse of read-only packet sections. */
public interface SectionRevision {
    long dodo$revision();
}

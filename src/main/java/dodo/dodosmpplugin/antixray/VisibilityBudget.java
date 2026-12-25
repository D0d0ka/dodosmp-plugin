package dodo.dodosmpplugin.antixray;

/** Shared CPU/work allowance. Expiry means defer or hide, never send real data. */
public final class VisibilityBudget {
    static final Exhausted EXHAUSTED = new Exhausted();
    private long nanos;
    private long started;
    private long deadline;
    private int steps;
    private int cells;
    private int depth;
    private long totalSteps;
    private long totalCells;

    public void reset(long nanos, int steps, int cells) {
        if (depth != 0) throw new IllegalStateException("Visibility work is still active");
        this.nanos = nanos;
        this.steps = steps;
        this.cells = cells;
    }

    public boolean start(long outerDeadline) {
        if (depth != 0) { depth++; return true; }
        if (nanos <= 0 || steps <= 0 || cells <= 0) return false;
        started = System.nanoTime();
        deadline = Math.min(outerDeadline, started + nanos);
        if (started >= deadline) return false;
        depth = 1;
        return true;
    }

    public void finish() {
        if (--depth == 0) nanos -= Math.max(0, System.nanoTime() - started);
    }

    public boolean available() {
        return depth > 0 && steps > 0 && cells > 0 && System.nanoTime() < deadline;
    }

    public boolean cell() {
        if (!available()) return false;
        cells--;
        totalCells++;
        return true;
    }

    void visit() {
        totalSteps++;
        if (--steps < 0 || (steps & 31) == 0 && System.nanoTime() >= deadline) throw EXHAUSTED;
    }

    public long totalSteps() { return totalSteps; }
    public long totalCells() { return totalCells; }

    static final class Exhausted extends RuntimeException {
        Exhausted() { super(null, null, false, false); }
    }
}

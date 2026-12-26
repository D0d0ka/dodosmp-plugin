package dodo.dodosmpplugin.anticheat;

/** Monotonic-time token bucket. Lagged packet bursts are allowed, sustained floods are not. */
public final class ActionBudget {
    private final double capacity;
    private final double perSecond;
    private double tokens;
    private long updated;

    public ActionBudget(double capacity, double perSecond, long now) {
        this.capacity = capacity;
        this.perSecond = perSecond;
        this.tokens = capacity;
        this.updated = now;
    }

    public boolean take(double amount, long now) {
        long elapsed = Math.max(0, now - updated);
        tokens = Math.min(capacity, tokens + elapsed / 1_000_000_000.0 * perSecond);
        updated = Math.max(updated, now);
        if (!Double.isFinite(amount) || amount < 0 || tokens + 1.0e-7 < amount) return false;
        tokens -= amount;
        return true;
    }
}

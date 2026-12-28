package dodo.dodosmpplugin.anticheat;

/** Monotonic token budget: tolerate manual/lag bursts while bounding sustained placement. */
public final class PlacementCadence {
    public static final int DEFAULT_BURST = 6;
    private double tokens = Double.NaN;
    private long updated;
    private boolean rejectionWindow;
    private long rejectionStart;
    private int rejections;

    public boolean ready(long now, int intervalMs, int burst) {
        refill(now, intervalMs, burst);
        return tokens + 1.0e-7 >= 1;
    }

    public void placed(long now, int intervalMs, int burst) {
        refill(now, intervalMs, burst);
        tokens = Math.max(0, tokens - 1);
    }

    private void refill(long now, int intervalMs, int burst) {
        if (Double.isNaN(tokens)) {
            tokens = burst;
            updated = now;
            return;
        }
        tokens = Math.min(burst, tokens + Math.max(0, now - updated) / (intervalMs * 1_000_000.0));
        updated = Math.max(updated, now);
    }

    /** A short bunch of delayed packets is not enough evidence for a warning. */
    public boolean warnForRejection(long now) {
        if (!rejectionWindow || now - rejectionStart > 2_000_000_000L) {
            rejectionWindow = true;
            rejectionStart = now;
            rejections = 1;
            return false;
        }
        rejections = Math.min(6, rejections + 1);
        return rejections >= 6 && now - rejectionStart >= 500_000_000L;
    }
}

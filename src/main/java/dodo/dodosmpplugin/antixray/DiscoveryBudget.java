package dodo.dodosmpplugin.antixray;

/** One server-wide flood-fill allowance; no per-player multiplication of CPU time. */
public final class DiscoveryBudget {
    private long remainingNanos;
    private long started, deadline;
    private int remainingNodes;
    private int remainingPackets;
    private long totalNodes;

    public void reset(long nanos, int nodes) { remainingNanos = nanos; remainingNodes = nodes; remainingPackets = 8; }
    public boolean start(long outerDeadline) {
        if (remainingNanos <= 0 || remainingNodes <= 0) return false;
        started = System.nanoTime();
        deadline = Math.min(outerDeadline, started + remainingNanos);
        return started < deadline;
    }
    public boolean node() {
        if (remainingNodes <= 0 || System.nanoTime() >= deadline) return false;
        remainingNodes--; totalNodes++; return true;
    }
    public void finish() { remainingNanos -= Math.max(0, System.nanoTime() - started); }
    public long totalNodes() { return totalNodes; }
    public boolean publish() { if (remainingPackets <= 0) return false; remainingPackets--; return true; }
}

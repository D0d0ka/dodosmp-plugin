package dodo.dodosmpplugin.anticheat;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.Map;
import java.util.Collections;

/** Exact rolling window; repeat detections of one check are coalesced before scoring. */
public final class WarningWindow {
    private record Event(long time, ViolationType type, int weight) {}
    public record Update(boolean counted, int points, int added) {}
    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private final EnumMap<ViolationType, Long> lastCounted = new EnumMap<>(ViolationType.class);
    private int points;

    public Update record(ViolationType type, int weight, long now, long window, long interval) {
        expire(now, window);
        Long previous = lastCounted.get(type);
        if (previous != null && now - previous < interval) return new Update(false, points, 0);
        lastCounted.put(type, now);
        if (weight > 0) {
            events.addLast(new Event(now, type, weight));
            points += weight;
        }
        return new Update(true, points, weight);
    }

    public int points(long now, long window) { expire(now, window); return points; }

    public Map<ViolationType, Integer> byType(long now, long window) {
        expire(now, window);
        Map<ViolationType, Integer> result = new EnumMap<>(ViolationType.class);
        for (Event event : events) result.merge(event.type, event.weight, Integer::sum);
        return Collections.unmodifiableMap(result);
    }

    private void expire(long now, long window) {
        while (!events.isEmpty() && now - events.peekFirst().time >= window) points -= events.removeFirst().weight;
    }

    public void clear() { events.clear(); lastCounted.clear(); points = 0; }
}

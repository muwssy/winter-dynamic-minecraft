package dev.winterdynamic;

import java.util.HashMap;
import java.util.Map;

/** Four steps per second. Players sharing a column share its timing. */
final class SnowPace {
    private record Traffic(long last, int count) {}
    private final Map<Long, Traffic> traffic = new HashMap<>();
    private final Map<Long, Long> nextChange = new HashMap<>();

    boolean ready(long pos, long step) {
        return step >= nextChange.getOrDefault(pos, 0L);
    }

    void changed(long pos, long step, boolean add, boolean storm) {
        int seconds = !add ? 75 : storm ? 45 : 90;
        nextChange.put(pos, step + seconds * 4L);
        traffic.remove(pos);
    }

    boolean walk(long pos, long step) {
        Traffic prior = traffic.get(pos);
        if (prior != null && step - prior.last < 4) return false;
        int count = prior == null || step - prior.last >= 480 ? 1 : prior.count + 1;
        traffic.put(pos, new Traffic(step, count % 4));
        return count == 4;
    }

    void prune(long step) {
        nextChange.values().removeIf(until -> until <= step);
        traffic.values().removeIf(t -> step - t.last >= 480);
    }
}

package vn.yourhrm.saas.internal.application.integration;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** {@link MinuteCounter} in this instance's memory: correct for one instance only (dev, tests, fallback). */
public class InMemoryMinuteCounter implements MinuteCounter {

    private record Window(long minute, long count) {
    }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    @Override
    public long increment(String key, long minute) {
        Window w = windows.compute(key, (k, old) -> old == null || old.minute() != minute ? new Window(minute, 1)
                : new Window(minute, old.count() + 1));
        if (windows.size() > 100_000) {
            windows.entrySet().removeIf(e -> e.getValue().minute() < minute);
        }
        return w.count();
    }

    @Override
    public void reset() {
        windows.clear();
    }
}

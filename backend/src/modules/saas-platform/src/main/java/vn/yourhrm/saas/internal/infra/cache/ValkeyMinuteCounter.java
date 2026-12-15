package vn.yourhrm.saas.internal.infra.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vn.yourhrm.saas.internal.application.integration.InMemoryMinuteCounter;
import vn.yourhrm.saas.internal.application.integration.MinuteCounter;

/**
 * {@link MinuteCounter} in Valkey (D-dev4-04, ADR-0003 §6): one atomic {@code INCR} + {@code EXPIRE} script per
 * request on key {@code yhrm:rl:<key>:<minute>} (expires after two minutes), so every instance counts the same
 * window. Keys carry ids only. When Valkey cannot be reached the request is counted in this instance's memory (the
 * limit then holds per instance) and a warning is logged at most once a minute: the API stays available.
 */
public class ValkeyMinuteCounter implements MinuteCounter {

    private static final Logger log = LoggerFactory.getLogger(ValkeyMinuteCounter.class);
    static final String SCRIPT = "local c = redis.call('INCR', KEYS[1]) "
            + "if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end return c";

    private final ValkeyPubSub valkey;
    private final InMemoryMinuteCounter fallback = new InMemoryMinuteCounter();
    private volatile long lastWarning;

    public ValkeyMinuteCounter(ValkeyPubSub valkey) {
        this.valkey = valkey;
    }

    @Override
    public long increment(String key, long minute) {
        try {
            Object reply = valkey.command("EVAL", SCRIPT, "1", "yhrm:rl:" + key + ":" + minute, "120");
            if (reply instanceof Long n) {
                return n;
            }
            throw new IllegalStateException("Unexpected Valkey reply " + reply);
        } catch (RuntimeException e) {
            long now = System.currentTimeMillis();
            if (now - lastWarning > 60_000) {
                lastWarning = now;
                log.warn("Rate limit counter in Valkey unavailable, counting per instance: {}", e.toString());
            }
            return fallback.increment(key, minute);
        }
    }
}

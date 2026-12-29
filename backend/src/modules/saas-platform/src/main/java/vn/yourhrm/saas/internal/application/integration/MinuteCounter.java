package vn.yourhrm.saas.internal.application.integration;

/**
 * Fixed one-minute request windows of the public API rate limits (BR-SAAS-057, D-dev4-04): {@link #increment}
 * counts one request under {@code key} in minute {@code minute} and returns the count so far. Valkey (shared by every
 * instance, ADR-0003 §6) when {@code yhrm.saas.api.rate-limit.valkey-uri} (default: the cache bus Valkey) is set,
 * else this instance's memory (dev / tests, a single instance).
 */
public interface MinuteCounter {

    long increment(String key, long minute);

    /** Test hook: forget the windows (in memory only). */
    default void reset() {
    }
}

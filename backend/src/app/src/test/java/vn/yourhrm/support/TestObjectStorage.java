package vn.yourhrm.support;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.shared.common.storage.ObjectStorage;

/**
 * Stand-in for the SaaS object storage (tests only): bytes in memory, keys checked against the tenant prefix, signed
 * URLs that only carry the key and expiry. Scans are reported by the tests through {@code DocumentScanResults}.
 */
public class TestObjectStorage implements ObjectStorage {

    private static final Map<String, byte[]> OBJECTS = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> SCAN_QUEUED = new ConcurrentHashMap<>();
    public static volatile Duration lastTtl;

    private static final Map<String, LocalDate> LOCKED_UNTIL = new ConcurrentHashMap<>();

    /** Object-lock retention date of a WORM object, or null when the key was stored without a lock. */
    public static LocalDate lockedUntil(String key) {
        return LOCKED_UNTIL.get(key);
    }

    /** Test back door: someone with storage-level access replaces an object (to prove the WORM check sees it). */
    public static void tamper(String key, byte[] content) {
        OBJECTS.put(key, content.clone());
    }

    public static boolean contains(String key) {
        return OBJECTS.containsKey(key);
    }

    public static boolean scanQueued(String key) {
        return SCAN_QUEUED.getOrDefault(key, false);
    }

    @Override
    public void put(UUID tenantId, String objectKey, String contentType, byte[] content, boolean scan) {
        if (!objectKey.startsWith(tenantId + "/")) {
            throw new IllegalArgumentException("Key outside the tenant prefix: " + objectKey);
        }
        if (LOCKED_UNTIL.containsKey(objectKey)) {
            throw new IllegalStateException("Object " + objectKey + " is locked (WORM)");
        }
        OBJECTS.put(objectKey, content.clone());
        SCAN_QUEUED.put(objectKey, scan);
    }

    @Override
    public boolean supportsObjectLock() {
        return true;
    }

    @Override
    public void putLocked(UUID tenantId, String objectKey, String contentType, byte[] content, LocalDate retainUntil) {
        if (!objectKey.startsWith(tenantId + "/")) {
            throw new IllegalArgumentException("Key outside the tenant prefix: " + objectKey);
        }
        synchronized (LOCKED_UNTIL) {
            if (LOCKED_UNTIL.containsKey(objectKey)) {
                if (!java.util.Arrays.equals(OBJECTS.get(objectKey), content)) {
                    throw new IllegalStateException("Object " + objectKey + " is locked (WORM) with other content");
                }
                return;
            }
            OBJECTS.put(objectKey, content.clone());
            LOCKED_UNTIL.put(objectKey, retainUntil);
        }
    }

    @Override
    public void delete(UUID tenantId, String objectKey) {
        if (!objectKey.startsWith(tenantId + "/")) {
            throw new IllegalArgumentException("Key outside the tenant prefix: " + objectKey);
        }
        LocalDate until = LOCKED_UNTIL.get(objectKey);
        if (until != null && !LocalDate.now().isAfter(until)) {
            throw new IllegalStateException("Object " + objectKey + " is locked (WORM) until " + until);
        }
        OBJECTS.remove(objectKey);
        LOCKED_UNTIL.remove(objectKey);
    }

    @Override
    public byte[] get(UUID tenantId, String objectKey) {
        if (!objectKey.startsWith(tenantId + "/")) {
            throw new IllegalArgumentException("Key outside the tenant prefix: " + objectKey);
        }
        byte[] b = OBJECTS.get(objectKey);
        if (b == null) {
            throw new IllegalStateException("No object " + objectKey);
        }
        return b.clone();
    }

    @Override
    public int deletePrefix(UUID tenantId, String prefix) {
        if (!prefix.startsWith(tenantId + "/")) {
            throw new IllegalArgumentException("Key outside the tenant prefix: " + prefix);
        }
        int n = 0;
        for (String key : List.copyOf(OBJECTS.keySet())) {
            if (key.startsWith(prefix)) {
                OBJECTS.remove(key);
                n++;
            }
        }
        return n;
    }

    @Override
    public URI signedDownloadUrl(UUID tenantId, String objectKey, String fileName, String contentType, Duration ttl) {
        lastTtl = ttl;
        return URI.create("https://storage.test/" + objectKey + "?expires=" + Instant.now().plus(ttl).getEpochSecond());
    }
}

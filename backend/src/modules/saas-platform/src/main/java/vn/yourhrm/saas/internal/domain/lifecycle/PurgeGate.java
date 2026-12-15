package vn.yourhrm.saas.internal.domain.lifecycle;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The safety gates of the tenant purge decided on 2026-12-15, kept apart so that the rules are easy to change once
 * legal / PO answer:
 * <ul>
 * <li><b>D-dev2-08</b> [verify-legal]: until legal + Architect settle what happens to the tenant's
 * {@code audit.audit_event} after the purge, a <em>real</em> tenant (not a sandbox, and activated at some point) is
 * not purged ({@code yhrm.saas.lifecycle.purge-block-real-tenants}, default true). Trials that never went live and
 * sandboxes may be.</li>
 * <li><b>D-dev2-10</b>: every store deployed in this environment ({@code yhrm.saas.lifecycle.purge-required-stores},
 * e.g. {@code object-storage,valkey,reporting-store} in production) must have a purge participant, otherwise the
 * approval is refused. The certificate lists as not covered only the known stores that are not deployed; search is
 * PostgreSQL full text, deleted with the rows.</li>
 * <li><b>D-dev2-11</b>: the purge never runs as a superuser (a superuser is a member of every role, so the D9 window
 * would be meaningless).</li>
 * </ul>
 */
public final class PurgeGate {

    /** Stores outside PostgreSQL that may hold tenant data; the certificate accounts for each. */
    public static final List<String> KNOWN_STORES = List.of("object-storage", "valkey", "reporting-store");
    public static final String OBJECT_STORAGE = "object-storage";
    public static final String SEARCH_NOTE = "search: PostgreSQL full text, deleted with the rows";

    private PurgeGate() {
    }

    /** True when the tenant counts as real for D-dev2-08: not a sandbox and activated at some point. */
    public static boolean realTenant(boolean sandbox, Instant activatedAt) {
        return !sandbox && activatedAt != null;
    }

    public static boolean blockedPendingLegal(boolean blockReal, boolean sandbox, Instant activatedAt) {
        return blockReal && realTenant(sandbox, activatedAt);
    }

    /** Normalised required store names (lower case, trimmed, no blanks). */
    public static Set<String> stores(Collection<String> names) {
        Set<String> out = new TreeSet<>();
        if (names != null) {
            for (String n : names) {
                if (n != null && !n.isBlank()) {
                    out.add(n.strip().toLowerCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    /**
     * The required stores with nothing to purge them: no participant of that name, and for {@link #OBJECT_STORAGE}
     * no object storage bean.
     */
    public static List<String> uncovered(Collection<String> required, Collection<String> participants,
            boolean objectStoragePresent) {
        Set<String> have = stores(participants);
        if (objectStoragePresent) {
            have.add(OBJECT_STORAGE);
        }
        List<String> missing = new ArrayList<>();
        for (String r : stores(required)) {
            if (!have.contains(r)) {
                missing.add(r);
            }
        }
        return missing;
    }

    /** The certificate's {@code notCovered}: known stores that were not purged because they are not deployed. */
    public static List<String> notCovered(Collection<String> purged) {
        Set<String> done = stores(purged);
        List<String> out = new ArrayList<>();
        for (String s : KNOWN_STORES) {
            if (!done.contains(s)) {
                out.add(s + ": not deployed in this environment");
            }
        }
        return out;
    }

    /** The certificate's view of the stores: purged ones with their counts, plus the search note. */
    public static Map<String, Object> coverage(Map<String, Object> purged) {
        Map<String, Object> m = new LinkedHashMap<>(purged);
        m.put("search", SEARCH_NOTE);
        return m;
    }

    /** Why the roles forbid running, or null. */
    public static String superuserProblem(String ownerRole, boolean ownerSuper, String sessionRole,
            boolean sessionSuper) {
        if (ownerSuper) {
            return "the purge owner role " + ownerRole + " is a superuser";
        }
        if (sessionSuper) {
            return "the session role " + sessionRole + " is a superuser";
        }
        return null;
    }
}

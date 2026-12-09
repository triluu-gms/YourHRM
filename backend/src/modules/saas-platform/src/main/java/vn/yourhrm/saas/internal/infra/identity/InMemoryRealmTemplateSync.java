package vn.yourhrm.saas.internal.infra.identity;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.saas.internal.application.identity.RealmTemplateSync;

/**
 * In-memory stand-in of {@link RealmTemplateSync} (tests, dev without Keycloak). Every dedicated realm exists unless
 * {@link #remove removed}; tests change the template with {@link #setTemplate} and make a realm fail with
 * {@link #failNext}.
 */
public class InMemoryRealmTemplateSync implements RealmTemplateSync {

    private volatile String template = "template-1";
    private final Map<String, String> applied = new ConcurrentHashMap<>();
    private final Set<String> missing = ConcurrentHashMap.newKeySet();
    private final Set<String> failing = ConcurrentHashMap.newKeySet();

    public void setTemplate(String fingerprint) {
        this.template = fingerprint;
    }

    /** The realm now carries {@code fingerprint} (e.g. as created). */
    public void mark(String realm, String fingerprint) {
        applied.put(realm, fingerprint);
    }

    public void remove(String realm) {
        missing.add(realm);
    }

    public void failNext(String realm) {
        failing.add(realm);
    }

    @Override
    public String templateFingerprint() {
        return template;
    }

    @Override
    public RealmState state(String realm) {
        return missing.contains(realm) ? new RealmState(false, null) : new RealmState(true, applied.get(realm));
    }

    @Override
    public String apply(String realm) {
        if (failing.remove(realm)) {
            throw new IllegalStateException("simulated sync failure of " + realm);
        }
        if (missing.contains(realm)) {
            throw new IllegalStateException("Realm " + realm + " does not exist");
        }
        applied.put(realm, template);
        return template;
    }
}

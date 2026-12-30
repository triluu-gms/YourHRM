package vn.yourhrm.saas.internal.infra.identity;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning;

/**
 * In-memory stand-in for Keycloak (dev without the admin client, integration tests): keeps organisations, users and
 * the activation links it "sent". Tests can make a step fail ({@link #failNext}) and complete an owner's setup
 * ({@link #completeSetup}).
 */
public class InMemoryIdentityProvisioning implements IdentityProvisioning {

    private static final Logger log = LoggerFactory.getLogger(InMemoryIdentityProvisioning.class);

    public record SentActivation(UUID identityId, Duration lifespan, URI redirectUri) {
    }

    private final Map<String, UUID> organizations = new ConcurrentHashMap<>();
    /** dedicated realm → tenant */
    private final Map<String, UUID> realms = new ConcurrentHashMap<>();
    private final Map<UUID, String> users = new ConcurrentHashMap<>();
    /** user → the Organizations it belongs to */
    private final Map<UUID, Set<String>> memberships = new ConcurrentHashMap<>();
    /** user → the tenant whose TERMINATING state closed the account */
    private final Map<UUID, UUID> closedBy = new ConcurrentHashMap<>();
    private final Set<UUID> complete = ConcurrentHashMap.newKeySet();
    private final List<SentActivation> sent = new CopyOnWriteArrayList<>();
    private final Set<String> failing = ConcurrentHashMap.newKeySet();
    private final Set<String> disabledRealms = ConcurrentHashMap.newKeySet();

    public InMemoryIdentityProvisioning() {
        log.warn("Identity provisioning is IN MEMORY (no yhrm.saas.identity.keycloak.base-url): no Keycloak "
                + "organisation, user or e-mail is created");
    }

    /** The next call of {@code operation} (createRealm, deleteRealm, setRealmEnabled, setOrganizationSignIn, purgeOrganization, createOrganization, inviteOwner, sendActivation) throws. */
    public void failNext(String operation) {
        failing.add(operation);
    }

    public void completeSetup(UUID identityId) {
        complete.add(identityId);
    }

    public boolean realmExists(String realm) {
        return realms.containsKey(realm);
    }

    public boolean organizationExists(String id) {
        return organizations.containsKey(id);
    }

    public boolean userExists(UUID id) {
        return users.containsKey(id);
    }

    public List<SentActivation> sent() {
        return List.copyOf(sent);
    }

    private void maybeFail(String op) {
        if (failing.remove(op)) {
            throw new IllegalStateException("simulated identity provider failure in " + op);
        }
    }

    @Override
    public String dedicatedRealmName(String slug) {
        return KeycloakAdmin.dedicatedRealmName(slug);
    }

    @Override
    public void createRealm(UUID tenantId, String realm, String displayName) {
        maybeFail("createRealm");
        if (realms.putIfAbsent(realm, tenantId) != null) {
            throw new IllegalStateException("Realm " + realm + " exists");
        }
    }

    @Override
    public void deleteRealm(String realm) {
        maybeFail("deleteRealm");
        realms.remove(realm);
        disabledRealms.remove(realm);
    }

    @Override
    public Optional<Boolean> realmEnabled(String realm) {
        return realms.containsKey(realm) ? Optional.of(!disabledRealms.contains(realm)) : Optional.empty();
    }

    @Override
    public boolean setRealmEnabled(String realm, boolean enabled) {
        maybeFail("setRealmEnabled");
        if (!realms.containsKey(realm)) {
            return false;
        }
        if (enabled) {
            disabledRealms.remove(realm);
        } else {
            disabledRealms.add(realm);
        }
        return true;
    }

    @Override
    public String createOrganization(String realm, UUID tenantId, String slug, String name) {
        maybeFail("createOrganization");
        String id = UUID.randomUUID().toString();
        organizations.put(id, tenantId);
        return id;
    }

    @Override
    public void deleteOrganization(String realm, String organizationId) {
        organizations.remove(organizationId);
        memberships.values().forEach(m -> m.remove(organizationId));
    }

    /** Makes {@code identityId} a member of {@code organizationId} as well (a user of two tenants). */
    public void addMember(String organizationId, UUID identityId) {
        memberships.computeIfAbsent(identityId, u -> ConcurrentHashMap.newKeySet()).add(organizationId);
    }

    /** The Organization of {@code tenantId}, if any. */
    public Optional<String> organizationOf(UUID tenantId) {
        return organizations.entrySet().stream().filter(e -> e.getValue().equals(tenantId)).map(Map.Entry::getKey)
                .findFirst();
    }

    /** True unless the account was closed with its tenant. */
    public boolean userEnabled(UUID identityId) {
        return users.containsKey(identityId) && !closedBy.containsKey(identityId);
    }

    @Override
    public Optional<OrganizationAccess> setOrganizationSignIn(String realm, UUID tenantId, boolean open) {
        maybeFail("setOrganizationSignIn");
        Optional<String> org = organizationOf(tenantId);
        if (org.isEmpty()) {
            return Optional.empty();
        }
        int changed = 0;
        int skipped = 0;
        for (Map.Entry<UUID, Set<String>> m : List.copyOf(memberships.entrySet())) {
            if (!m.getValue().contains(org.get())) {
                continue;
            }
            if (open) {
                if (closedBy.remove(m.getKey(), tenantId)) {
                    changed++;
                }
            } else if (m.getValue().size() > 1) {
                skipped++;
            } else if (closedBy.putIfAbsent(m.getKey(), tenantId) == null) {
                changed++;
            }
        }
        return Optional.of(new OrganizationAccess(org.get(), changed, skipped));
    }

    @Override
    public Optional<OrganizationPurge> purgeOrganization(String realm, UUID tenantId) {
        maybeFail("purgeOrganization");
        Optional<String> org = organizationOf(tenantId);
        if (org.isEmpty()) {
            return Optional.empty();
        }
        int deleted = 0;
        int kept = 0;
        for (Map.Entry<UUID, Set<String>> m : List.copyOf(memberships.entrySet())) {
            if (!m.getValue().contains(org.get())) {
                continue;
            }
            if (m.getValue().size() > 1) {
                kept++;
            } else {
                removeUser(realm, m.getKey());
                deleted++;
            }
        }
        deleteOrganization(realm, org.get());
        return Optional.of(new OrganizationPurge(org.get(), deleted, kept));
    }

    @Override
    public UUID inviteOwner(String realm, String organizationId, String email, String fullName, String locale) {
        maybeFail("inviteOwner");
        UUID id = UUID.randomUUID();
        users.put(id, email);
        addMember(organizationId, id);
        return id;
    }

    @Override
    public void addOrganizationMember(String realm, String organizationId, UUID identityId) {
        maybeFail("addOrganizationMember");
        if (!organizations.containsKey(organizationId)) {
            throw new IllegalStateException("No organization " + organizationId);
        }
        addMember(organizationId, identityId);
    }

    /** Whether {@code identityId} is a member of {@code organizationId}. */
    public boolean isMember(String organizationId, UUID identityId) {
        return memberships.getOrDefault(identityId, Set.of()).contains(organizationId);
    }

    @Override
    public void removeUser(String realm, UUID identityId) {
        users.remove(identityId);
        complete.remove(identityId);
        memberships.remove(identityId);
        closedBy.remove(identityId);
    }

    @Override
    public void sendActivation(String realm, UUID identityId, Duration lifespan, URI redirectUri) {
        maybeFail("sendActivation");
        sent.add(new SentActivation(identityId, lifespan, redirectUri));
    }

    @Override
    public boolean setupComplete(String realm, UUID identityId) {
        return complete.contains(identityId);
    }
}

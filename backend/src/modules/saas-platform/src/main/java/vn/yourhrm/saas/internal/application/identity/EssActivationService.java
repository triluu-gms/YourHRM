package vn.yourhrm.saas.internal.application.identity;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.IdentityState;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.NewIdentity;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.identity.IdentityStore;
import vn.yourhrm.saas.internal.infra.identity.IdentityStore.Activation;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Bulk ESS activation by HR (BR-SAAS-045, US-SAAS-028). For each selected user account:
 * <ul>
 *   <li>no e-mail on file: <b>skipped</b>, no Keycloak identity, no activation code, no ESS (R3-05); the user is on
 *       the "printed payslip" list ({@link #withoutEmail()});</li>
 *   <li>status other than ACTIVE / INVITED: skipped;</li>
 *   <li>identity already holding a password: already active;</li>
 *   <li>otherwise the Keycloak identity is created in the tenant's Organization (username
 *       {@code <tenant slug>.<login>}), linked to the Core user, and Keycloak e-mails a one-time activation link
 *       valid for the policy's {@code activationLinkHours}: first sign-in by that e-mailed link, then the user sets their
 *       own password. No shared default password exists. The link can be resent up to {@code activationMaxResends}
 *       times.</li>
 * </ul>
 * No e-mail address, code or link is stored in {@code saas}; {@code saas.ess_activation} only tracks the outcome.
 */
@Service
public class EssActivationService {

    private static final Logger log = LoggerFactory.getLogger(EssActivationService.class);
    private static final int MAX_BATCH = 1000;

    public record Item(UUID userAccountId, String login, String displayName, String status, String reason,
            Instant expiresAt, int sentCount) {
    }

    public record BatchResult(UUID batchId, Map<String, Integer> counts, List<Item> items) {
    }

    private final IdentityStore store;
    private final IdentityProvider idp;
    private final TenantUserDirectory directory;
    private final IdentitySyncService sync;
    private final BusinessClock clock;
    private final TransactionTemplate tx;

    EssActivationService(IdentityStore store, IdentityProvider idp, TenantUserDirectory directory,
            IdentitySyncService sync, BusinessClock clock, @Qualifier(SaasDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.idp = idp;
        this.directory = directory;
        this.sync = sync;
        this.clock = clock;
        this.tx = new TransactionTemplate(tm);
    }

    public BatchResult activate(List<UUID> userAccountIds) {
        if (userAccountIds == null || userAccountIds.isEmpty()) {
            throw ApiException.unprocessable("no-users", "Select at least one user to activate");
        }
        if (userAccountIds.size() > MAX_BATCH) {
            throw ApiException.unprocessable("batch-too-large", "At most " + MAX_BATCH + " users per activation");
        }
        UUID tenant = tenant();
        UUID actor = TenantContext.current().userAccountId();
        UUID batch = vn.yourhrm.shared.common.id.Ids.newId();
        IdentityPolicy policy = sync.policy();
        String slug = tx.execute(s -> store.tenantSlug(tenant))
                .orElseThrow(() -> ApiException.notFound("Tenant", tenant));
        Map<UUID, DirectoryUser> users = directory.findAll(tenant, userAccountIds).stream()
                .collect(Collectors.toMap(DirectoryUser::userAccountId, Function.identity()));
        List<Item> items = new ArrayList<>();
        for (UUID id : new LinkedHashSet<>(userAccountIds)) {
            DirectoryUser u = users.get(id);
            if (u == null) {
                items.add(new Item(id, null, null, "NOT_FOUND", "UNKNOWN_USER", null, 0));
                continue;
            }
            items.add(activateOne(tenant, batch, actor, slug, policy, u));
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        items.forEach(i -> counts.merge(i.status(), 1, Integer::sum));
        return new BatchResult(batch, counts, items);
    }

    private Item activateOne(UUID tenant, UUID batch, UUID actor, String slug, IdentityPolicy policy, DirectoryUser u) {
        if (!"ACTIVE".equals(u.status()) && !"INVITED".equals(u.status())) {
            return record(tenant, batch, actor, u, null, "SKIPPED_STATUS", "STATUS_" + u.status(), null);
        }
        if (u.email() == null || u.email().isBlank()) {
            // R3-05: no e-mail -> no identity, no activation code, no ESS; HR hands out the printed payslip.
            return record(tenant, batch, actor, u, null, "SKIPPED_NO_EMAIL", "NO_EMAIL", null);
        }
        UUID identity = u.identityId();
        try {
            if (identity != null) {
                Optional<IdentityState> state = idp.state(identity);
                if (state.isPresent() && state.get().hasPassword()) {
                    return record(tenant, batch, actor, u, identity, "ALREADY_ACTIVE", null, null);
                }
            } else {
                identity = idp.ensureIdentity(tenant, new NewIdentity(username(slug, u.login()), u.email(),
                        u.displayName(), u.locale()));
                directory.linkIdentity(tenant, u.userAccountId(), identity);
            }
            idp.sendActivation(identity, Duration.ofHours(policy.activationLinkHours()), u.locale());
        } catch (RuntimeException e) {
            log.warn("ESS activation of user {} in tenant {} failed: {}", u.userAccountId(), tenant, e.getMessage());
            return record(tenant, batch, actor, u, identity, "FAILED", "IDP_ERROR", null);
        }
        return record(tenant, batch, actor, u, identity, "SENT", null,
                clock.now().plus(Duration.ofHours(policy.activationLinkHours())));
    }

    /** Resends the activation e-mail of a user whose activation is still pending (US-SAAS-028). */
    public Item resend(UUID userAccountId) {
        UUID tenant = tenant();
        UUID actor = TenantContext.current().userAccountId();
        IdentityPolicy policy = sync.policy();
        Activation current = tx.execute(s -> store.activation(tenant, userAccountId))
                .orElseThrow(() -> ApiException.notFound("ESS activation", userAccountId));
        if (!"SENT".equals(current.status())) {
            throw ApiException.conflict("activation-not-pending", "The activation is " + current.status()
                    + "; start a new activation instead");
        }
        if (current.sentCount() - 1 >= policy.activationMaxResends()) {
            throw ApiException.conflict("resend-limit", "The activation was already resent "
                    + (current.sentCount() - 1) + " times");
        }
        DirectoryUser u = directory.find(tenant, userAccountId)
                .orElseThrow(() -> ApiException.notFound("User", userAccountId));
        if (u.email() == null || u.email().isBlank()) {
            throw ApiException.unprocessable("no-email", "The user has no e-mail address; no activation is sent");
        }
        IdentityState state = IdentityAccessService.call(() -> idp.state(current.identityId())).orElseThrow(
                () -> ApiException.unprocessable("no-identity", "The identity no longer exists; activate again"));
        if (state.hasPassword()) {
            tx.executeWithoutResult(s -> store.markActivated(tenant, userAccountId));
            throw ApiException.conflict("already-active", "The user has already activated the account");
        }
        IdentityAccessService.call(() -> {
            idp.sendActivation(current.identityId(), Duration.ofHours(policy.activationLinkHours()), u.locale());
            return 0;
        });
        return record(tenant, current.batchId(), actor, u, current.identityId(), "SENT", null,
                clock.now().plus(Duration.ofHours(policy.activationLinkHours())));
    }

    /** The activation rows, optionally of one batch or one status. */
    public List<Item> list(UUID batchId, String status) {
        UUID tenant = tenant();
        List<Activation> rows = tx.execute(s -> store.activations(tenant, batchId, status));
        Map<UUID, DirectoryUser> users = directory.findAll(tenant, rows.stream().map(Activation::userAccountId).toList())
                .stream().collect(Collectors.toMap(DirectoryUser::userAccountId, Function.identity()));
        return rows.stream().map(a -> {
            DirectoryUser u = users.get(a.userAccountId());
            return new Item(a.userAccountId(), u == null ? null : u.login(), u == null ? null : u.displayName(),
                    a.status(), a.skipReason(), a.expiresAt(), a.sentCount());
        }).toList();
    }

    /** Employees without e-mail: no ESS in Phase 1, HR gives them a printed payslip (R3-05, BR-PAY-102). */
    public List<Item> withoutEmail() {
        return list(null, "SKIPPED_NO_EMAIL");
    }

    private Item record(UUID tenant, UUID batch, UUID actor, DirectoryUser u, UUID identity, String status,
            String reason, Instant expiresAt) {
        Instant sentAt = "SENT".equals(status) ? clock.now() : null;
        tx.executeWithoutResult(s -> store.upsertActivation(tenant, u.userAccountId(), identity, batch, status, sentAt,
                expiresAt, reason, actor));
        int sent = tx.execute(s -> store.activation(tenant, u.userAccountId()).map(Activation::sentCount).orElse(0));
        return new Item(u.userAccountId(), u.login(), u.displayName(), status, reason, expiresAt, sent);
    }

    static String username(String slug, String login) {
        return (slug + "." + login).toLowerCase(Locale.ROOT);
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}

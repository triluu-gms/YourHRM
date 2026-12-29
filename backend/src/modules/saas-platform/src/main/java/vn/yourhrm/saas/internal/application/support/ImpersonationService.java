package vn.yourhrm.saas.internal.application.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.support.ImpersonationStore;
import vn.yourhrm.saas.internal.infra.support.ImpersonationStore.SessionRow;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.GrantRow;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.NewAccess;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * "View as user" inside a support grant (BR-SAAS-035). The grant's operator starts a session as one active tenant user
 * when the grant is usable now and the tenant approved impersonation in it ({@code allows_impersonation}); read only
 * unless asked for and the grant is READ_WRITE. Core then acts as the user under both identities on every operator
 * request ({@code SaasSupportGrants#impersonation}), refusing approvals, password/MFA, pay release and signing. A
 * new session replaces the open one; it ends by the operator or with the grant. Start and end are in the operator
 * access log (IMPERSONATION, with the user) and the platform audit chain.
 */
@Service
public class ImpersonationService {

    /** The view of one session for the operator console. */
    public record SessionView(UUID id, UUID tenantId, UUID supportGrantId, UUID impersonatedUserId, String userName,
            String reason, boolean readWrite, java.time.Instant startedAt, java.time.Instant endedAt,
            String endReason) {
    }

    public record StartRequest(UUID userAccountId, String reason, Boolean readWrite) {
    }

    private final SupportGrantStore grants;
    private final ImpersonationStore store;
    private final ObjectProvider<TenantUserDirectory> directory;
    private final PlatformAudit audit;
    private final BusinessClock clock;
    private final JsonMapper json;
    private final TransactionTemplate platformTx;

    public ImpersonationService(SupportGrantStore grants, ImpersonationStore store,
            ObjectProvider<TenantUserDirectory> directory, PlatformAudit audit, BusinessClock clock, JsonMapper json,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTxManager) {
        this.grants = grants;
        this.store = store;
        this.directory = directory;
        this.audit = audit;
        this.clock = clock;
        this.json = json;
        this.platformTx = new TransactionTemplate(platformTxManager);
    }

    public SessionView start(UUID tenantId, UUID grantId, StartRequest r, String operatorName) {
        UUID op = requireOperator();
        if (r == null || r.userAccountId() == null) {
            throw ApiException.unprocessable("user-required", "Name the tenant user to view as");
        }
        if (r.reason() == null || r.reason().isBlank()) {
            throw ApiException.unprocessable("reason-required", "Explain why you view as this user");
        }
        GrantRow g = ownGrant(tenantId, grantId, op);
        if (!g.allowsImpersonation()) {
            throw ApiException.unprocessable("impersonation-not-consented",
                    "The tenant did not approve \"view as user\" in this support grant");
        }
        if (!SupportGrantService.isOpen(g) || g.validTo() == null || !clock.now().isBefore(g.validTo())) {
            throw ApiException.conflict("grant-not-usable", "Impersonation needs an approved support grant inside its"
                    + " window (it is " + g.status() + ")");
        }
        boolean readWrite = Boolean.TRUE.equals(r.readWrite());
        if (readWrite && !g.readWrite()) {
            throw ApiException.unprocessable("grant-read-only", "A READ grant allows read-only impersonation only");
        }
        DirectoryUser user = user(tenantId, r.userAccountId())
                .orElseThrow(() -> ApiException.notFound("user account", r.userAccountId()));
        if (!"ACTIVE".equals(user.status())) {
            throw ApiException.unprocessable("user-not-active", "Only an active user can be viewed as");
        }
        String name = operatorName == null || operatorName.isBlank() ? op.toString() : operatorName.strip();
        UUID id = platformTx.execute(s -> {
            store.endOpen(true, tenantId, grantId, "REPLACED").ifPresent(prev -> logSession(g, name, prev, "SESSION_END"));
            UUID sid = store.insert(tenantId, grantId, op, name, user.userAccountId(), r.reason().strip(), readWrite);
            SessionRow row = store.ofGrantAsPlatform(tenantId, grantId).stream().filter(x -> x.id().equals(sid))
                    .findFirst().orElseThrow();
            logSession(g, name, row, "SESSION_START");
            audit.record("support.ImpersonationStarted", tenantId, Map.of("support_grant_id", grantId.toString(),
                    "impersonation_id", sid.toString(), "user_account_id", user.userAccountId().toString(),
                    "read_write", readWrite));
            return sid;
        });
        return list(tenantId, grantId).stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow();
    }

    public SessionView end(UUID tenantId, UUID grantId) {
        UUID op = requireOperator();
        GrantRow g = ownGrant(tenantId, grantId, op);
        SessionRow ended = platformTx.execute(s -> {
            SessionRow row = store.endOpen(true, tenantId, grantId, "ENDED_BY_OPERATOR")
                    .orElseThrow(() -> ApiException.conflict("no-impersonation", "No open impersonation session"));
            logSession(g, row.operatorDisplay(), row, "SESSION_END");
            audit.record("support.ImpersonationEnded", tenantId, Map.of("support_grant_id", grantId.toString(),
                    "impersonation_id", row.id().toString()));
            return row;
        });
        return list(tenantId, grantId).stream().filter(v -> v.id().equals(ended.id())).findFirst().orElseThrow();
    }

    public List<SessionView> list(UUID tenantId, UUID grantId) {
        UUID op = requireOperator();
        ownGrant(tenantId, grantId, op);
        List<SessionRow> rows = platformTx.execute(s -> store.ofGrantAsPlatform(tenantId, grantId));
        Map<UUID, String> names = new LinkedHashMap<>();
        TenantUserDirectory dir = directory.getIfAvailable();
        if (dir != null && !rows.isEmpty()) {
            inTenant(tenantId, () -> dir.findAll(tenantId, rows.stream().map(SessionRow::impersonatedUserId)
                    .distinct().toList())).forEach(u -> names.put(u.userAccountId(), u.displayName()));
        }
        return rows.stream().map(x -> new SessionView(x.id(), x.tenantId(), x.supportGrantId(),
                x.impersonatedUserId(), names.get(x.impersonatedUserId()), x.reason(), x.readWrite(), x.startedAt(),
                x.endedAt(), x.endReason())).toList();
    }

    private void logSession(GrantRow g, String operatorName, SessionRow row, String action) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("impersonationId", row.id().toString());
        detail.put("readWrite", row.readWrite());
        detail.put("masked", !g.includesSensitive());
        detail.put("reason", row.reason());
        if (row.endReason() != null) {
            detail.put("endReason", row.endReason());
        }
        grants.insertAccessAsPlatform(new NewAccess(g.tenantId(), g.operatorId(), operatorName, "IMPERSONATION",
                g.id(), row.id(), g.ticketRef(), SupportGrantService.reasonOf(g), action, g.modules(),
                "impersonation_session", null, json.writeValueAsString(detail), null, null, row.impersonatedUserId()));
    }

    private GrantRow ownGrant(UUID tenantId, UUID grantId, UUID op) {
        return platformTx.execute(s -> grants.findAsPlatform(tenantId, grantId, false))
                .filter(x -> x.operatorId().equals(op))
                .orElseThrow(() -> ApiException.notFound("support grant", grantId));
    }

    private java.util.Optional<DirectoryUser> user(UUID tenantId, UUID userId) {
        TenantUserDirectory dir = directory.getIfAvailable();
        return dir == null ? java.util.Optional.empty() : inTenant(tenantId, () -> dir.find(tenantId, userId));
    }

    private static UUID requireOperator() {
        UUID op = PlatformContext.operatorId();
        if (op == null) {
            throw new IllegalStateException("A signed-in platform operator is required");
        }
        return op;
    }

    private static <T> T inTenant(UUID tenantId, Callable<T> op) {
        try {
            return TenantContext.callWith(new TenantContext(tenantId, null, null, null, null), op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

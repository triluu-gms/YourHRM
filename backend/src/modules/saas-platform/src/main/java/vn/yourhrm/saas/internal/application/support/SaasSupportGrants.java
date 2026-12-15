package vn.yourhrm.saas.internal.application.support;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.support.ImpersonationStore;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.GrantRow;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.NewAccess;
import vn.yourhrm.shared.auth.api.spi.SupportGrants;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;

/**
 * The support grant registry Core asks on every request of an operator token (BR-CORE-041, BR-SAAS-033/037): reads
 * {@code saas.support_grant} in the token's tenant context (RLS), and records each accepted request in the operator
 * access log the tenant sees. The first accepted request makes the grant ACTIVE and starts the session
 * (SESSION_START); then one row per request: VIEW (read), CHANGE (write) or EXPORT (an export path). The masked flag
 * says whether sensitive data was hidden (BR-SAAS-034).
 */
@Component
class SaasSupportGrants implements SupportGrants {

    private final SupportGrantStore store;
    private final BreakGlassService breakGlass;
    private final ImpersonationStore impersonations;
    private final JsonMapper json;

    SaasSupportGrants(SupportGrantStore store, BreakGlassService breakGlass, ImpersonationStore impersonations,
            JsonMapper json) {
        this.store = store;
        this.breakGlass = breakGlass;
        this.impersonations = impersonations;
        this.json = json;
    }

    /** The open "view as user" session of the grant, only when the tenant approved impersonation (BR-SAAS-035). */
    @Override
    @SaasTransactional(readOnly = true)
    public Optional<Impersonation> impersonation(UUID tenantId, UUID grantId) {
        boolean consented = store.find(tenantId, grantId, false).map(GrantRow::allowsImpersonation).orElse(false);
        if (!consented) {
            return Optional.empty();
        }
        return impersonations.open(tenantId, grantId)
                .map(x -> new Impersonation(x.id(), x.impersonatedUserId(), x.readWrite()));
    }

    /**
     * A support grant of the tenant, else an approved two-person break-glass access that names this tenant
     * (BR-SAAS-036: the operator token carries the request id as {@code support_grant_id}).
     */
    @Override
    @SaasTransactional(readOnly = true)
    public Optional<Grant> find(UUID tenantId, UUID grantId) {
        Optional<Grant> grant = store.find(tenantId, grantId, false).map(g -> new Grant(g.id(), g.tenantId(),
                g.operatorId(), g.ticketRef(), g.modules(), g.readWrite(), g.includesSensitive(), g.status(),
                g.approvedBy(), g.validFrom(), g.validTo()));
        return grant.isPresent() ? grant : Optional.ofNullable(breakGlass.grantFor(tenantId, grantId));
    }

    @Override
    @SaasTransactional
    public void recordAccess(Grant grant, Access access) {
        String ip = RequestOrigin.optional().map(RequestOrigin::clientIp).orElse(null);
        GrantRow g = store.find(grant.tenantId(), grant.id(), false).orElse(null);
        if (g == null) {
            breakGlass.recordAccess(grant, action(access.method(), access.path()), access.method(), access.path(),
                    access.auditEventId(), ip);
            return;
        }
        if (store.markActive(g.tenantId(), g.id())) {
            store.insertAccess(false, new NewAccess(g.tenantId(), g.operatorId(), SupportGrantService.display(g),
                    "SUPPORT_SESSION", g.id(), g.id(), g.ticketRef(), SupportGrantService.reasonOf(g),
                    "SESSION_START", g.modules(), "support_grant", null,
                    json.writeValueAsString(Map.of("accessMode", g.accessMode(), "masked", !g.includesSensitive(),
                            "validTo", String.valueOf(g.validTo()))), ip, null));
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("method", access.method());
        detail.put("path", access.path());
        detail.put("masked", !g.includesSensitive());
        if (access.refusal() != null) {
            detail.put("blocked", access.refusal());
        }
        var imp = g.allowsImpersonation() ? impersonations.open(g.tenantId(), g.id()) : Optional.<ImpersonationStore.SessionRow>empty();
        imp.ifPresent(x -> detail.put("impersonationId", x.id().toString()));
        store.insertAccess(false, new NewAccess(g.tenantId(), g.operatorId(), SupportGrantService.display(g),
                imp.isPresent() ? "IMPERSONATION" : "SUPPORT_SESSION", g.id(),
                imp.map(ImpersonationStore.SessionRow::id).orElse(g.id()), g.ticketRef(),
                SupportGrantService.reasonOf(g), action(access.method(), access.path()), g.modules(), "http_request",
                access.auditEventId(), json.writeValueAsString(detail), ip, null,
                imp.map(ImpersonationStore.SessionRow::impersonatedUserId).orElse(null)));
    }

    static String action(String method, String path) {
        String p = path == null ? "" : path.toLowerCase();
        if (p.contains("/export") || p.contains("/download") || p.contains("/bank-file") || p.endsWith(".xlsx")
                || p.endsWith(".csv") || p.endsWith(".zip")) {
            return "EXPORT";
        }
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method)
                ? "VIEW" : "CHANGE";
    }
}

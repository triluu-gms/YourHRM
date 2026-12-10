package vn.yourhrm.saas.internal.application.support;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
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
    private final JsonMapper json;

    SaasSupportGrants(SupportGrantStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    @Override
    @SaasTransactional(readOnly = true)
    public Optional<Grant> find(UUID tenantId, UUID grantId) {
        return store.find(tenantId, grantId, false).map(g -> new Grant(g.id(), g.tenantId(), g.operatorId(),
                g.ticketRef(), g.modules(), g.readWrite(), g.includesSensitive(), g.status(), g.approvedBy(),
                g.validFrom(), g.validTo()));
    }

    @Override
    @SaasTransactional
    public void recordAccess(Grant grant, Access access) {
        GrantRow g = store.find(grant.tenantId(), grant.id(), false).orElseThrow();
        String ip = RequestOrigin.optional().map(RequestOrigin::clientIp).orElse(null);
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
        store.insertAccess(false, new NewAccess(g.tenantId(), g.operatorId(), SupportGrantService.display(g),
                "SUPPORT_SESSION", g.id(), g.id(), g.ticketRef(), SupportGrantService.reasonOf(g),
                action(access.method(), access.path()), g.modules(), "http_request", access.auditEventId(),
                json.writeValueAsString(detail), ip, null));
    }

    static String action(String method, String path) {
        String p = path == null ? "" : path.toLowerCase();
        if (p.contains("/export") || p.endsWith(".xlsx") || p.endsWith(".csv")) {
            return "EXPORT";
        }
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method)
                ? "VIEW" : "CHANGE";
    }
}

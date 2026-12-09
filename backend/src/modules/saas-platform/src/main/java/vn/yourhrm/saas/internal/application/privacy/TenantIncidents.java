package vn.yourhrm.saas.internal.application.privacy;

import java.util.List;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.privacy.TenantIncidentStore;
import vn.yourhrm.saas.internal.infra.privacy.TenantIncidentStore.TenantIncident;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** The security incidents the tenant is affected by, as the vendor shared them (BR-SAAS-084). */
@Service
public class TenantIncidents {

    private final TenantIncidentStore store;

    public TenantIncidents(TenantIncidentStore store) {
        this.store = store;
    }

    @SaasTransactional(readOnly = true)
    public List<TenantIncident> list() {
        return store.list(TenantContext.current().tenantId());
    }
}

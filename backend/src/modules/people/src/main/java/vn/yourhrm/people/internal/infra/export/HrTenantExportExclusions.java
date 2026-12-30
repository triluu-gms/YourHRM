package vn.yourhrm.people.internal.infra.export;

import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;

/**
 * People columns left out of the full tenant export by design (SAAS-P2C-02; declared by R2-Dev2, P2C2-INTEGRATE): the
 * SHA-256 of a pre-boarding invitation link secret (a credential verifier).
 */
@Component
class HrTenantExportExclusions implements TenantExportExclusions {

    @Override
    public Map<String, TenantExportExclusion> excludedColumns() {
        return Map.of("hr.preboarding_invitation.secret_sha256", TenantExportExclusion.SECURITY_SECRET);
    }
}

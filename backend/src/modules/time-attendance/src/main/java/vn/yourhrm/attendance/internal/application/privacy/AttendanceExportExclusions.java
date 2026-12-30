package vn.yourhrm.attendance.internal.application.privacy;

import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;

/**
 * T&A columns left out of the full tenant export by design (SAAS-P2C-02; declared by R2-Dev2, P2C2-INTEGRATE): the
 * SHA-256 of a device agent token (a credential verifier).
 */
@Component
class AttendanceExportExclusions implements TenantExportExclusions {

    @Override
    public Map<String, TenantExportExclusion> excludedColumns() {
        return Map.of("att.device_agent_credential.secret_sha256", TenantExportExclusion.SECURITY_SECRET);
    }
}

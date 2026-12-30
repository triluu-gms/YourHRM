package vn.yourhrm.core.internal.application;

import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;

/**
 * Core columns left out of the full tenant export by design (SAAS-P2C-02, CORE-P2C-15; declared by R2-Dev2,
 * P2C2-INTEGRATE): the import staging rows (temporary, destroyed after 30 days), the per-job data key that seals them,
 * and the hash of a workflow action link secret. The audit-chain hashes are integrity evidence, not secrets: they are
 * exported as ordinary columns.
 */
@Component
class CoreTenantExportExclusions implements TenantExportExclusions {

    @Override
    public Map<String, TenantExportExclusion> excludedColumns() {
        return Map.of(
                "core.import_row.payload_enc", TenantExportExclusion.TRANSIENT_STAGING,
                "core.import_job.wrapped_dek", TenantExportExclusion.SECURITY_SECRET,
                "core.workflow_action_link.secret_sha256", TenantExportExclusion.SECURITY_SECRET);
    }
}

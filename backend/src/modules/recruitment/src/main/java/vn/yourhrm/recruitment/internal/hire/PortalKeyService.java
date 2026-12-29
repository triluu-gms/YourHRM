package vn.yourhrm.recruitment.internal.hire;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.internal.hire.PortalSigningKeys.KeyStatus;
import vn.yourhrm.recruitment.internal.hire.PortalSigningKeys.Rotation;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Rotation of the tenant's candidate portal signing key (D-rec-dev4-02 (1)): {@code MANUAL} keeps the retired version
 * valid for the grace period, {@code COMPROMISED} refuses every link and session signed before at once (links must
 * then be re-issued). Audited as {@code ROTATE_PORTAL_KEY} (versions and reason, never key material). Scheduled
 * rotation needs no call: {@link PortalSigningKeys} rotates a key older than the maximum age when a link is issued.
 */
@Service
public class PortalKeyService {

    static final Set<String> REASONS = Set.of(PortalSigningKeys.MANUAL, PortalSigningKeys.COMPROMISED);

    private final PortalSigningKeys keys;
    private final AuditLog audit;

    public PortalKeyService(PortalSigningKeys keys, AuditLog audit) {
        this.keys = keys;
        this.audit = audit;
    }

    @RecTransactional(readOnly = true)
    public List<KeyStatus> statuses() {
        return keys.statuses(TenantContext.current().tenantId());
    }

    @RecTransactional
    public Rotation rotate(String reason) {
        String r = reason == null ? PortalSigningKeys.MANUAL : reason.strip().toUpperCase(java.util.Locale.ROOT);
        if (!REASONS.contains(r)) {
            throw ApiException.unprocessable("invalid-rotation-reason", "The reason is MANUAL or COMPROMISED");
        }
        Rotation rotation = keys.rotate(TenantContext.current().tenantId(), r);
        Map<String, String> details = new LinkedHashMap<>();
        details.put("reason", r);
        details.put("activeVersion", Integer.toString(rotation.activeVersion()));
        if (rotation.previousVersion() != null) {
            details.put("previousVersion", rotation.previousVersion().toString());
            details.put("previousVerifyUntil", rotation.previousVerifyUntil().toString());
        }
        audit.record(new BusinessAction("ROTATE_PORTAL_KEY", "rec", "portal_signing_key", null, null, details));
        return rotation;
    }
}

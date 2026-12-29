package vn.yourhrm.recruitment.internal.hire;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.hire.PortalSigningKeys.KeyStatus;
import vn.yourhrm.recruitment.internal.hire.PortalSigningKeys.Rotation;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Candidate portal signing keys of the tenant (D-rec-dev4-02): versions (no key material) and rotation. On the tenant
 * API chain (JWT): the path is outside {@code /api/v1/recruitment/portal/**}.
 */
@Entitled(CandidatePortalService.MODULE)
@RestController
@RequestMapping("/api/v1/recruitment/portal-keys")
class PortalKeyController {

    private final PortalKeyService keys;

    PortalKeyController(PortalKeyService keys) {
        this.keys = keys;
    }

    record RotateRequest(String reason) {
    }

    @GetMapping
    @RequiresPermission(RecruitmentPermissions.PORTAL_KEY_MANAGE)
    public List<KeyStatus> statuses() {
        return keys.statuses();
    }

    @PostMapping("/rotate")
    @RequiresPermission(RecruitmentPermissions.PORTAL_KEY_MANAGE)
    public Rotation rotate(@RequestBody(required = false) RotateRequest r) {
        return keys.rotate(r == null ? null : r.reason());
    }
}

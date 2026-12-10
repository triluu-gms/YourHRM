package vn.yourhrm.core.internal.web;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.UserProvisioningService;
import vn.yourhrm.core.internal.application.UserProvisioningService.PlannedAccount;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The People-driven user lifecycle as HR sees it (US-CORE-031/032): accounts prepared for hires that have not started
 * yet ({@code kind=UPCOMING}), employments whose access ends on a planned date ({@code REVOCATIONS}) and the changes of
 * the last 30 days ({@code RECENT}). Read-only: the accounts follow People's events.
 */
@RestController
@RequestMapping("/api/v1/core/user-provisioning")
class UserProvisioningController {

    private final UserProvisioningService provisioning;

    UserProvisioningController(UserProvisioningService provisioning) {
        this.provisioning = provisioning;
    }

    @GetMapping
    @RequiresPermission(value = CorePermissions.USER_VIEW, tenantWide = true)
    public List<PlannedAccount> planned(@RequestParam(name = "kind", defaultValue = "UPCOMING") String kind) {
        return provisioning.planned(kind);
    }
}

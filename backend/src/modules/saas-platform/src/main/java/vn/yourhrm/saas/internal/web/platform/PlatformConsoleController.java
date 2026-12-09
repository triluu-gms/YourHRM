package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_APPROVER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_AUTHOR;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_PUBLISHER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.MASTER_DATA_APPROVER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.MASTER_DATA_AUTHOR;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SECURITY_OFFICER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SUPPORT_AGENT;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.catalogue.TenantCatalogueService;
import vn.yourhrm.saas.internal.application.catalogue.TenantCatalogueService.Console;
import vn.yourhrm.saas.internal.application.catalogue.TenantCatalogueService.TenantEntry;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** The operator console (US-SAAS-013): role-based menu and the tenant catalogue. */
@RestController
@RequestMapping("/api/v1/platform/console")
class PlatformConsoleController {

    private final TenantCatalogueService catalogue;

    PlatformConsoleController(TenantCatalogueService catalogue) {
        this.catalogue = catalogue;
    }

    @GetMapping
    @RequiresPlatformRole({LEGAL_AUTHOR, LEGAL_APPROVER, LEGAL_PUBLISHER, COMMERCIAL_ADMIN, PLATFORM_OPS,
        SUPPORT_AGENT, MASTER_DATA_AUTHOR, MASTER_DATA_APPROVER, SECURITY_OFFICER})
    public Console console() {
        return catalogue.console(PlatformOperator.current());
    }

    @GetMapping("/tenants")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, SUPPORT_AGENT, PLATFORM_OPS, SECURITY_OFFICER})
    public List<TenantEntry> tenants(@RequestParam(required = false) String state,
            @RequestParam(required = false) String q) {
        return OperatorCall.call(() -> catalogue.tenants(state, q));
    }
}

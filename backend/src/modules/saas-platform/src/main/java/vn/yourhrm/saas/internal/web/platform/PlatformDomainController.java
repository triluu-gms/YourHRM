package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.whitelabel.DomainRecheckService;
import vn.yourhrm.saas.internal.application.whitelabel.DomainRecheckService.DomainRow;
import vn.yourhrm.saas.internal.application.whitelabel.DomainRecheckService.Report;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Operators: every tenant's sender domain and custom host name, and a re-check on demand (BR-SAAS-029/030). */
@RestController
@RequestMapping("/api/v1/platform/ops/domains")
class PlatformDomainController {

    private final DomainRecheckService domains;

    PlatformDomainController(DomainRecheckService domains) {
        this.domains = domains;
    }

    @GetMapping
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<DomainRow> list() {
        return OperatorCall.call(domains::overview);
    }

    @PostMapping("/recheck")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Report recheck() {
        return OperatorCall.call(domains::recheck);
    }
}

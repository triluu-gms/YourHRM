package vn.yourhrm.recruitment.internal.privacy;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.internal.privacy.PortalConsentService.PortalConsents;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * Candidate portal: the candidate's consents (BR-REC-059, BR-REC-024; P2C). No JWT: the signed link / session is in
 * the body and checked by {@link PortalConsentService}, which binds the link's tenant and the Recruitment entitlement.
 */
@Baseline("candidate portal: no tenant user; the link binds the tenant and the service checks module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/portal/consents")
class PortalConsentController {

    private final PortalConsentService service;

    PortalConsentController(PortalConsentService service) {
        this.service = service;
    }

    record TokenRequest(@NotBlank String token) {
    }

    record DecisionRequest(@NotBlank String token, boolean consent, Integer noticeVersion) {
    }

    @PostMapping
    @PublicEndpoint(reason = "candidate magic link: the signed link / session in the body authenticates the call")
    public PortalConsents list(@Valid @RequestBody TokenRequest r) {
        return service.list(r.token());
    }

    @PostMapping("/{purpose}")
    @PublicEndpoint(reason = "candidate magic link: the signed link / session in the body authenticates the call")
    public PortalConsents decide(@PathVariable String purpose, @Valid @RequestBody DecisionRequest r) {
        return service.decide(r.token(), purpose, r.consent(), r.noticeVersion());
    }
}

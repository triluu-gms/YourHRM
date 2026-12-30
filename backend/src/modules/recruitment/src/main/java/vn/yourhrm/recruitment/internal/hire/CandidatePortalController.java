package vn.yourhrm.recruitment.internal.hire;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.internal.hire.CandidatePortalService.PortalView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * Candidate portal API (C25 stand-in, NFR-REC-011). No JWT: the signed link / session is in the BODY (never in a
 * header or the URL, so it is not logged by proxies) and is checked by {@link CandidatePortalService}, which binds the
 * link's tenant and checks the Recruitment entitlement itself.
 */
@Baseline("candidate portal: no tenant user; the link binds the tenant and the service checks module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/portal")
class CandidatePortalController {

    private final CandidatePortalService portal;

    CandidatePortalController(CandidatePortalService portal) {
        this.portal = portal;
    }

    record TokenRequest(@NotBlank String token) {
    }

    record ItemRequest(@NotBlank String token, String value, Map<String, String> details) {
    }

    @PostMapping("/session")
    @PublicEndpoint(reason = "candidate magic link: the signed link / session in the body authenticates the call")
    public PortalView open(@Valid @RequestBody TokenRequest r) {
        return portal.open(r.token());
    }

    @PostMapping("/preboarding/items/{itemCode}")
    @PublicEndpoint(reason = "candidate magic link: the signed link / session in the body authenticates the call")
    public PortalView submit(@PathVariable String itemCode, @Valid @RequestBody ItemRequest r) {
        return portal.submit(r.token(), itemCode, r.value(), r.details());
    }
}

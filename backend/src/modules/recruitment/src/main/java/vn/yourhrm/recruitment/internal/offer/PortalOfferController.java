package vn.yourhrm.recruitment.internal.offer;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.internal.interview.SelectionPortal;
import vn.yourhrm.recruitment.internal.offer.OfferService.PortalOffer;
import vn.yourhrm.recruitment.internal.offer.OfferService.RespondCommand;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * Candidate portal: the candidate reads and answers their sent offer (D-rec-dev3-02, BR-REC-045/046). No JWT: the
 * signed link / session of purpose OFFER is in the body and is checked by {@link SelectionPortal}, which binds the
 * link's tenant and checks the Recruitment entitlement. The link reaches only its own application's offer; the
 * answer is recorded with its evidence (time, client address, portal link).
 */
@Baseline("candidate portal: no tenant user; the link binds the tenant and the service checks module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/portal/offers")
class PortalOfferController {

    private final SelectionPortal portal;
    private final OfferService offers;

    PortalOfferController(SelectionPortal portal, OfferService offers) {
        this.portal = portal;
        this.offers = offers;
    }

    record TokenRequest(@NotBlank String token) {
    }

    /** {@code response}: ACCEPT, DECLINE (with a reason code) or REQUEST_CHANGE. */
    record AnswerRequest(@NotBlank String token, @NotBlank String response, String declineReasonCode,
            String comment) {
    }

    /** {@code session}: the token for the next call; {@code offer} is null when no offer was sent yet. */
    record PortalOfferView(String session, PortalOffer offer) {
    }

    @PostMapping
    @PublicEndpoint(reason = "candidate magic link: the signed link / session in the body authenticates the call")
    public PortalOfferView get(@Valid @RequestBody TokenRequest r, HttpServletRequest http) {
        return portal.call(r.token(), SelectionPortal.OFFER, http.getRemoteAddr(),
                c -> new PortalOfferView(c.session(), offers.forPortal(c.applicationId()).orElse(null)));
    }

    @PostMapping("/{id}/response")
    @PublicEndpoint(reason = "candidate magic link: the signed link / session in the body authenticates the call")
    public PortalOfferView answer(@PathVariable UUID id, @Valid @RequestBody AnswerRequest r,
            HttpServletRequest http) {
        return portal.call(r.token(), SelectionPortal.OFFER, http.getRemoteAddr(),
                c -> new PortalOfferView(c.session(), offers.respondFromPortal(c.applicationId(), id,
                        new RespondCommand(r.response(), r.declineReasonCode(), r.comment()), c.linkId(),
                        c.clientIp())));
    }
}

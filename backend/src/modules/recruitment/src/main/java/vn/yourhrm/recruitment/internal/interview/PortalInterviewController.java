package vn.yourhrm.recruitment.internal.interview;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.internal.interview.InterviewService.PortalInterview;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * Candidate portal: interview slot choice (D-rec-dev3-02, BR-REC-034). No JWT: the signed link / session of purpose
 * INTERVIEW is in the body (never in a header or the URL) and is checked by {@link SelectionPortal}, which binds the
 * link's tenant and checks the Recruitment entitlement. The link reaches only its own application's interviews.
 */
@Baseline("candidate portal: no tenant user; the link binds the tenant and the service checks module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/portal/interviews")
class PortalInterviewController {

    private final SelectionPortal portal;
    private final InterviewService interviews;

    PortalInterviewController(SelectionPortal portal, InterviewService interviews) {
        this.portal = portal;
        this.interviews = interviews;
    }

    record TokenRequest(@NotBlank String token) {
    }

    record SelectRequest(@NotBlank String token, @NotNull Instant start) {
    }

    /** {@code session}: the token for the next call (sliding idle timeout). */
    record PortalInterviews(String session, List<PortalInterview> interviews) {
    }

    record PortalInterviewResult(String session, PortalInterview interview) {
    }

    @PostMapping
    @PublicEndpoint(reason = "candidate magic link: the signed link / session in the body authenticates the call")
    public PortalInterviews list(@Valid @RequestBody TokenRequest r, HttpServletRequest http) {
        return portal.call(r.token(), SelectionPortal.INTERVIEW, http.getRemoteAddr(),
                c -> new PortalInterviews(c.session(), interviews.forPortal(c.applicationId())));
    }

    @PostMapping("/{id}/select-slot")
    @PublicEndpoint(reason = "candidate magic link: the signed link / session in the body authenticates the call")
    public PortalInterviewResult select(@PathVariable UUID id, @Valid @RequestBody SelectRequest r,
            HttpServletRequest http) {
        return portal.call(r.token(), SelectionPortal.INTERVIEW, http.getRemoteAddr(),
                c -> new PortalInterviewResult(c.session(),
                        interviews.selectSlotFromPortal(c.applicationId(), id, r.start())));
    }
}

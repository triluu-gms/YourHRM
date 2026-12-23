package vn.yourhrm.people.internal.web.preboarding;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.people.internal.application.preboarding.PreboardingPortalService;
import vn.yourhrm.people.internal.application.preboarding.PreboardingPortalService.PortalView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * Pre-hire portal of direct hires (BR-PPL-061). No JWT: the signed link / session is in the BODY (never in the URL, so
 * proxies do not log it) and is checked by {@link PreboardingPortalService}, which binds the link's tenant and checks
 * the People entitlement itself.
 */
@Baseline("pre-hire portal: no tenant user; the link binds the tenant and the service checks module.hr")
@RestController
@RequestMapping("/api/v1/people/preboarding-portal")
class PreboardingPortalController {

    private static final String REASON =
            "pre-hire magic link: the signed link / session in the body authenticates the call";

    private final PreboardingPortalService portal;

    PreboardingPortalController(PreboardingPortalService portal) {
        this.portal = portal;
    }

    record TokenRequest(@NotBlank String token) {
    }

    record ValueRequest(@NotBlank String token, String value, Boolean consent) {
    }

    @PostMapping("/session")
    @PublicEndpoint(reason = REASON)
    public PortalView open(@Valid @RequestBody TokenRequest r) {
        return portal.open(r.token());
    }

    @PostMapping("/items/{itemCode}")
    @PublicEndpoint(reason = REASON)
    public PortalView value(@PathVariable String itemCode, @Valid @RequestBody ValueRequest r) {
        return portal.value(r.token(), itemCode, r.value(), r.consent());
    }

    @PostMapping(value = "/items/{itemCode}/document", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PublicEndpoint(reason = REASON)
    public PortalView document(@PathVariable String itemCode, @RequestParam("token") String token,
            @RequestParam("file") MultipartFile file) throws IOException {
        return portal.document(token, itemCode, file.getOriginalFilename(), file.getContentType(), file.getBytes());
    }

    @PostMapping("/submit")
    @PublicEndpoint(reason = REASON)
    public PortalView submit(@Valid @RequestBody TokenRequest r) {
        return portal.submit(r.token());
    }
}

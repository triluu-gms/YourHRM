package vn.yourhrm.saas.internal.web.billing;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.billing.SelfService;
import vn.yourhrm.saas.internal.application.billing.SignupService;
import vn.yourhrm.saas.internal.application.billing.SignupService.SignupInput;
import vn.yourhrm.saas.internal.application.billing.SignupService.SignupView;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/** Self-service trial sign-up of an anonymous visitor (BR-SAAS-004): request, e-mail code, provisioning. */
@RestController
@RequestMapping("/api/v1/public/signup")
class PublicSignupController {

    record Verify(String code, String address) {
    }

    private final SignupService signups;

    PublicSignupController(SignupService signups) {
        this.signups = signups;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PublicEndpoint(reason = "A prospect signs up before any account exists; proven by the e-mail code, rate-limited")
    public SignupView start(@RequestBody SignupInput body, HttpServletRequest request) {
        String ip = request.getRemoteAddr();
        return SelfService.call("signup", () -> signups.start(body, ip));
    }

    @PostMapping("/{signupId}/otp")
    @PublicEndpoint(reason = "Re-sends the code of a pending sign-up to its own e-mail only")
    public SignupView resend(@PathVariable UUID signupId) {
        return SelfService.call("signup", () -> signups.resend(signupId));
    }

    @PostMapping("/{signupId}/verify")
    @PublicEndpoint(reason = "The e-mail code is the proof; 5 wrong codes lock the sign-up")
    public SignupView verify(@PathVariable UUID signupId, @RequestBody Verify body) {
        return SelfService.call("signup", () -> signups.verify(signupId, body == null ? null : body.code(),
                body == null ? null : body.address()));
    }
}

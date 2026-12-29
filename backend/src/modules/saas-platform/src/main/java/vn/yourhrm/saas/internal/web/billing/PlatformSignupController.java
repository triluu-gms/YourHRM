package vn.yourhrm.saas.internal.web.billing;

import vn.yourhrm.shared.common.time.BusinessClock;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.billing.SignupService;
import vn.yourhrm.saas.internal.application.billing.SignupService.CampaignInput;
import vn.yourhrm.saas.internal.application.billing.SignupService.SignupView;
import vn.yourhrm.saas.internal.application.billing.TrialService;
import vn.yourhrm.saas.internal.application.billing.TrialService.TrialReport;
import vn.yourhrm.saas.internal.infra.billing.TrialStore.Campaign;
import vn.yourhrm.saas.internal.infra.billing.TrialStore.Signup;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Trial campaigns, sign-up review and the trial expiry run of the back-office (BR-SAAS-004/005). */
@RestController
@RequestMapping("/api/v1/platform/billing")
class PlatformSignupController {

    record Reason(String reason) {
    }

    record Day(LocalDate day) {
    }

    /** A sign-up without its OTP hash. */
    record SignupRow(UUID id, String email, String phone, String fullName, String companyName, String taxCode,
            String campaignCode, boolean sampleData, String status, String duplicateReason, UUID duplicateTenantId,
            UUID tenantId, String error, java.time.Instant createdAt, java.time.Instant verifiedAt) {

        static SignupRow of(Signup s) {
            return new SignupRow(s.id(), s.email(), s.phone(), s.fullName(), s.companyName(), s.taxCode(),
                    s.campaignCode(), s.sampleData(), s.status(), s.duplicateReason(), s.duplicateTenantId(),
                    s.tenantId(), s.error(), s.createdAt(), s.verifiedAt());
        }
    }

    private final SignupService signups;
    private final TrialService trials;

    PlatformSignupController(SignupService signups, TrialService trials) {
        this.signups = signups;
        this.trials = trials;
    }

    @GetMapping("/trial-campaigns")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public List<Campaign> campaigns() {
        return BillingOperatorCall.call(signups::campaigns);
    }

    @PutMapping("/trial-campaigns")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public Campaign saveCampaign(@RequestBody CampaignInput body) {
        return BillingOperatorCall.call(() -> signups.saveCampaign(body));
    }

    @GetMapping("/signups")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public List<SignupRow> signups(@RequestParam(required = false) String status,
            @RequestParam(required = false) Integer limit) {
        return BillingOperatorCall.call(() -> signups.signups(status, limit).stream().map(SignupRow::of).toList());
    }

    @PostMapping("/signups/{signupId}/approve")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public SignupView approve(@PathVariable UUID signupId) {
        return BillingOperatorCall.call(() -> signups.approve(signupId));
    }

    @PostMapping("/signups/{signupId}/reject")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public SignupView reject(@PathVariable UUID signupId, @RequestBody Reason body) {
        return BillingOperatorCall.call(() -> signups.reject(signupId, body == null ? null : body.reason()));
    }

    /** The trial expiry step on demand (the nightly job runs it every day). */
    @PostMapping("/trial-runs")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public TrialReport run(@RequestBody(required = false) Day body) {
        LocalDate day = body == null || body.day() == null ? LocalDate.now(BusinessClock.VIETNAM) : body.day();
        return BillingOperatorCall.call(() -> trials.run(day));
    }
}

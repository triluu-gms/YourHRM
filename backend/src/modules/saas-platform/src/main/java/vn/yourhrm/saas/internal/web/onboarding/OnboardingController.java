package vn.yourhrm.saas.internal.web.onboarding;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.onboarding.OnboardingService;
import vn.yourhrm.saas.internal.application.onboarding.OnboardingService.Progress;
import vn.yourhrm.saas.internal.application.onboarding.OnboardingService.StepRequest;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Onboarding wizard (BR-SAAS-074): progress of the set-up steps, marked done / skipped / reopened by the admin. */
@RestController
@RequestMapping("/api/v1/saas/onboarding")
class OnboardingController {

    private final OnboardingService onboarding;

    OnboardingController(OnboardingService onboarding) {
        this.onboarding = onboarding;
    }

    @GetMapping
    @RequiresPermission(value = SaasPermissions.GOLIVE_VIEW, tenantWide = true)
    public Progress progress() {
        return onboarding.progress();
    }

    @PostMapping("/steps/{code}/done")
    @RequiresPermission(value = SaasPermissions.GOLIVE_UPDATE, tenantWide = true)
    public Progress done(@PathVariable String code, @RequestBody(required = false) StepRequest r) {
        return onboarding.mark(code, "MANUAL_DONE", r);
    }

    @PostMapping("/steps/{code}/skip")
    @RequiresPermission(value = SaasPermissions.GOLIVE_UPDATE, tenantWide = true)
    public Progress skip(@PathVariable String code, @RequestBody(required = false) StepRequest r) {
        return onboarding.mark(code, "SKIPPED", r);
    }

    @DeleteMapping("/steps/{code}")
    @RequiresPermission(value = SaasPermissions.GOLIVE_UPDATE, tenantWide = true)
    public Progress reopen(@PathVariable String code) {
        return onboarding.reopen(code);
    }
}

package vn.yourhrm.payroll.internal.web.payslip;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.internal.application.payslip.PayslipSettings;
import vn.yourhrm.payroll.internal.web.EssStepUp;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Re-authentication before an employee opens their own payslips (BR-SAAS-077 on the PWA, SAAS-P2C-12): the list, the
 * content and the PDF link answer 403 {@code step-up-required} unless the session carries a fresh step-up
 * ({@link EssStepUp}), when the tenant setting {@link PayslipSettings#VIEW_STEP_UP} is {@code ALWAYS}, or is
 * {@code PWA} (default) and the request comes from the installed app ({@value #CLIENT_HEADER}: {@code pwa}, sent by
 * the ESS shell in standalone display mode). The header only chooses the stricter path; a web client that omits it
 * gets the plain web behaviour, which {@code ALWAYS} closes for tenants that want it everywhere.
 */
@Component
class PayslipViewStepUp {

    static final String CLIENT_HEADER = "X-Yhrm-Client";

    private final Settings settings;
    private final BusinessClock clock;
    private final EssStepUp stepUp;

    PayslipViewStepUp(Settings settings, BusinessClock clock, EssStepUp stepUp) {
        this.settings = settings;
        this.clock = clock;
        this.stepUp = stepUp;
    }

    void require(HttpServletRequest request) {
        if (needed(mode(), request.getHeader(CLIENT_HEADER))) {
            stepUp.require();
        }
    }

    static boolean needed(String mode, String client) {
        return switch (mode) {
            case "NEVER" -> false;
            case "ALWAYS" -> true;
            default -> "pwa".equalsIgnoreCase(client == null ? null : client.strip());
        };
    }

    private String mode() {
        try {
            String v = settings.stringValue(PayslipSettings.VIEW_STEP_UP, Settings.Scope.tenant(), clock.today());
            return v == null || v.isBlank() ? "PWA" : v.strip().toUpperCase(java.util.Locale.ROOT);
        } catch (RuntimeException e) {
            return "PWA";
        }
    }
}

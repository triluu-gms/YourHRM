package vn.yourhrm.payroll.internal.application.payslip;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * Payslip notifications through Core (US-PAY-094): {@link #PUBLISHED} tells the employee their payslip of a period is
 * on ESS (deep link). The only placeholder is the period; amounts never travel in the text (BR-CORE-074).
 */
@Component
public class PayslipNotifications implements NotificationTemplateCatalogue {

    /** To the employee: the payslip of {@code period} is published on ESS (notice + deep link, no attachment). */
    public static final String PUBLISHED = "pay.PayslipPublished";

    static final Placeholder PERIOD = new Placeholder("period", Kind.TEXT);

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        out.add(new NotificationTemplateDefinition(PUBLISHED, "PAYSLIP", true, "IN_APP", "vi-VN",
                "Phiếu lương kỳ {{period}}", "Phiếu lương kỳ {{period}} của bạn đã được phát hành trên ESS.", "TEXT",
                List.of(PERIOD), false));
        out.add(new NotificationTemplateDefinition(PUBLISHED, "PAYSLIP", true, "IN_APP", "en-US",
                "Payslip {{period}}", "Your payslip for {{period}} is available on ESS.", "TEXT", List.of(PERIOD),
                false));
        return out;
    }
}

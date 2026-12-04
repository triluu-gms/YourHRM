package vn.yourhrm.payroll.internal.application.payslip;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * Payslip notifications through Core (US-PAY-094/096, decisions P15-02, P15-04). One notification per delivery, the
 * event chosen by the employee's channel and password:
 * <ul>
 *   <li>{@link #PUBLISHED}: in-app + e-mail notice with the ESS deep link, no attachment (no password set, or the
 *       tenant/legal entity is link-only);</li>
 *   <li>{@link #EMAILED}: in-app + e-mail with the payslip PDF protected by the employee's own password (the registered
 *       attachment exception of BR-CORE-074, R2-17);</li>
 *   <li>{@link #PUBLISHED_ESS}: in-app only (the employee chose ESS only).</li>
 * </ul>
 * The only placeholder is the period; amounts never travel in the text (BR-CORE-074).
 */
@Component
public class PayslipNotifications implements NotificationTemplateCatalogue {

    /** To the employee: the payslip of {@code period} is published on ESS (notice + deep link, no attachment). */
    public static final String PUBLISHED = "pay.PayslipPublished";
    /** To the employee: the payslip of {@code period} attached, protected with their own password. */
    public static final String EMAILED = "pay.PayslipEmailed";
    /** To the employee who chose ESS only: in-app notice, no e-mail. */
    public static final String PUBLISHED_ESS = "pay.PayslipPublishedEss";

    static final Placeholder PERIOD = new Placeholder("period", Kind.TEXT);

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        for (String event : List.of(PUBLISHED, EMAILED, PUBLISHED_ESS)) {
            out.add(new NotificationTemplateDefinition(event, "PAYSLIP", true, "IN_APP", "vi-VN",
                    "Phiếu lương kỳ {{period}}", "Phiếu lương kỳ {{period}} của bạn đã được phát hành trên ESS.",
                    "TEXT", List.of(PERIOD), false));
            out.add(new NotificationTemplateDefinition(event, "PAYSLIP", true, "IN_APP", "en-US",
                    "Payslip {{period}}", "Your payslip for {{period}} is available on ESS.", "TEXT",
                    List.of(PERIOD), false));
        }
        out.add(new NotificationTemplateDefinition(PUBLISHED, "PAYSLIP", true, "EMAIL", "vi-VN",
                "Phiếu lương kỳ {{period}}", "Phiếu lương kỳ {{period}} của bạn đã được phát hành. Vui lòng đăng nhập"
                        + " ESS để xem và tải phiếu lương: {{deepLink}}\n\nĐể nhận phiếu lương đính kèm e-mail, hãy"
                        + " đặt mật khẩu phiếu lương trên ESS.", "TEXT", List.of(PERIOD), false));
        out.add(new NotificationTemplateDefinition(PUBLISHED, "PAYSLIP", true, "EMAIL", "en-US",
                "Payslip {{period}}", "Your payslip for {{period}} has been published. Sign in to ESS to view and"
                        + " download it: {{deepLink}}\n\nTo receive it attached to this e-mail, set a payslip password"
                        + " on ESS.", "TEXT", List.of(PERIOD), false));
        out.add(new NotificationTemplateDefinition(EMAILED, "PAYSLIP", true, "EMAIL", "vi-VN",
                "Phiếu lương kỳ {{period}}", "Phiếu lương kỳ {{period}} của bạn được đính kèm, bảo vệ bằng mật khẩu"
                        + " phiếu lương bạn đã đặt trên ESS. Bạn cũng có thể xem trên ESS: {{deepLink}}", "TEXT",
                List.of(PERIOD), true));
        out.add(new NotificationTemplateDefinition(EMAILED, "PAYSLIP", true, "EMAIL", "en-US",
                "Payslip {{period}}", "Your payslip for {{period}} is attached, protected with the payslip password you"
                        + " set on ESS. It is also on ESS: {{deepLink}}", "TEXT", List.of(PERIOD), true));
        return out;
    }
}

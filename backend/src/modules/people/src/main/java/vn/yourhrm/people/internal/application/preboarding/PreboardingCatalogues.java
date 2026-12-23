package vn.yourhrm.people.internal.application.preboarding;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;

/**
 * Notifications and settings of the pre-hire portal (BR-PPL-061). Placeholders carry the employee number and dates
 * only, never the values the new hire typed.
 */
@Component
public class PreboardingCatalogues implements NotificationTemplateCatalogue, SettingCatalogue {

    /** A direct hire's item list is prepared: HR issues the link and hands it over. */
    public static final String EVENT_READY = "hr.PreboardingReady";
    /** The new hire submitted the portal: HR verifies the items. */
    public static final String EVENT_SUBMITTED = "hr.PreboardingSubmitted";

    /** Prepare the pre-hire portal automatically for direct hires approved before their start date. */
    public static final String SETTING_ENABLED = "hr.preboarding_enabled";
    /** Validity of a pre-hire portal link in days. */
    public static final String SETTING_LINK_DAYS = "hr.preboarding_link_days";

    private static final Placeholder EMPLOYEE_NO = new Placeholder("employeeNo", Kind.TEXT);
    private static final Placeholder HIRE_DATE = new Placeholder("hireDate", Kind.DATE);

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        add(out, EVENT_READY,
                "Chuẩn bị hồ sơ trước khi nhận việc: {{employeeNo}}",
                "Nhân viên {{employeeNo}} (ngày vào làm {{hireDate}}) cần hoàn thiện hồ sơ trước khi nhận việc. "
                        + "Hãy tạo đường dẫn cổng hồ sơ và gửi cho người lao động.",
                "Pre-hire documents: {{employeeNo}}",
                "Employee {{employeeNo}} (start date {{hireDate}}) should complete the pre-hire documents. Issue the "
                        + "portal link and hand it to the new hire.");
        add(out, EVENT_SUBMITTED,
                "Hồ sơ trước khi nhận việc đã gửi: {{employeeNo}}",
                "Nhân viên {{employeeNo}} (ngày vào làm {{hireDate}}) đã gửi hồ sơ. Vui lòng kiểm tra và xác nhận.",
                "Pre-hire documents submitted: {{employeeNo}}",
                "Employee {{employeeNo}} (start date {{hireDate}}) submitted the pre-hire documents. Please review "
                        + "them.");
        return out;
    }

    private static void add(List<NotificationTemplateDefinition> out, String event, String subjectVi, String bodyVi,
            String subjectEn, String bodyEn) {
        List<Placeholder> p = List.of(EMPLOYEE_NO, HIRE_DATE);
        out.add(new NotificationTemplateDefinition(event, "WORKFLOW", false, "IN_APP", "vi-VN", subjectVi, bodyVi,
                "TEXT", p, false));
        out.add(new NotificationTemplateDefinition(event, "WORKFLOW", false, "IN_APP", "en-US", subjectEn, bodyEn,
                "TEXT", p, false));
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(
                new SettingDefinition(SETTING_ENABLED, "BOOL", List.of(), true, Set.of("TENANT", "LEGAL_ENTITY"),
                        false, false,
                        "Chuẩn bị cổng hồ sơ trước khi nhận việc cho nhân viên tuyển trực tiếp",
                        "Prepare the pre-hire portal for direct hires"),
                new SettingDefinition(SETTING_LINK_DAYS, "INT", List.of(), 14, Set.of("TENANT", "LEGAL_ENTITY"),
                        false, false,
                        "Số ngày hiệu lực của đường dẫn cổng hồ sơ trước khi nhận việc",
                        "Days a pre-hire portal link stays valid"));
    }
}

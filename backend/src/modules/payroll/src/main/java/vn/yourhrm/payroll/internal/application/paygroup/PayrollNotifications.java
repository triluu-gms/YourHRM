package vn.yourhrm.payroll.internal.application.paygroup;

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
 * Payroll's pay-calendar notifications (US-PAY-019) and nightly-job incidents (BR-PAY-084) through Core, and their
 * setting. Placeholders are dates, codes and counts only; the period or report is behind the deep link. Every template exists in-app and by e-mail, in Vietnamese and English.
 */
@Component
public class PayrollNotifications implements NotificationTemplateCatalogue, SettingCatalogue {

    /** To the holders of {@code pay.paygroup.update} of the legal entity: the approval deadline of a period is near. */
    public static final String APPROVAL_DUE = "pay.PayrollApprovalDue";

    /**
     * To the holders of {@code pay.job.view} (tenant-wide): the payroll nightly job found drifts between runs and T&amp;A
     * periods, or a step failed (BR-PAY-084, P21-01). Placeholders: date, outcome and count only.
     */
    public static final String JOB_INCIDENTS = "pay.PayrollJobIncidents";

    /** Days before a period's approval deadline the payroll administrators are reminded (0 = off). */
    public static final String SETTING_APPROVAL_DAYS = "pay.reminder_approval_days";

    private static final Placeholder GROUP = new Placeholder("payGroup", Kind.TEXT);
    private static final Placeholder START = new Placeholder("periodStart", Kind.DATE);
    private static final Placeholder END = new Placeholder("periodEnd", Kind.DATE);
    private static final Placeholder DEADLINE = new Placeholder("approvalDeadline", Kind.DATE);
    private static final Placeholder PAY_DATE = new Placeholder("payDate", Kind.DATE);

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<Placeholder> ph = List.of(GROUP, START, END, DEADLINE, PAY_DATE);
        String subjectVi = "Hạn phê duyệt lương {{payGroup}} kỳ {{periodStart}} - {{periodEnd}}: {{approvalDeadline}}";
        String bodyVi = "Bảng lương nhóm {{payGroup}} kỳ {{periodStart}} - {{periodEnd}} cần được phê duyệt trước "
                + "ngày {{approvalDeadline}} để chi trả đúng ngày {{payDate}}.";
        String subjectEn = "Payroll {{payGroup}} {{periodStart}} - {{periodEnd}} to be approved by "
                + "{{approvalDeadline}}";
        String bodyEn = "The payroll of pay group {{payGroup}} for {{periodStart}} - {{periodEnd}} is due for approval "
                + "by {{approvalDeadline}} to be paid on {{payDate}}.";
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        out.add(new NotificationTemplateDefinition(APPROVAL_DUE, "REMINDER", false, "IN_APP", "vi-VN", subjectVi,
                bodyVi, "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(APPROVAL_DUE, "REMINDER", false, "IN_APP", "en-US", subjectEn,
                bodyEn, "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(APPROVAL_DUE, "REMINDER", false, "EMAIL", "vi-VN", subjectVi,
                bodyVi + " {{deepLink}}", "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(APPROVAL_DUE, "REMINDER", false, "EMAIL", "en-US", subjectEn,
                bodyEn + " {{deepLink}}", "TEXT", ph, false));
        List<Placeholder> job = List.of(new Placeholder("runOn", Kind.DATE), new Placeholder("outcome", Kind.TEXT),
                new Placeholder("incidents", Kind.TEXT));
        String jobSubjectVi = "Job lương đêm {{runOn}}: {{outcome}} ({{incidents}} sai lệch)";
        String jobBodyVi = "Job lương hằng đêm ngày {{runOn}} kết thúc với kết quả {{outcome}}: {{incidents}} sai lệch "
                + "giữa trạng thái bảng lương và kỳ công cần xử lý.";
        String jobSubjectEn = "Payroll nightly job {{runOn}}: {{outcome}} ({{incidents}} incidents)";
        String jobBodyEn = "The payroll nightly job of {{runOn}} ended with {{outcome}}: {{incidents}} drifts between "
                + "payroll runs and attendance periods need attention.";
        out.add(new NotificationTemplateDefinition(JOB_INCIDENTS, "REMINDER", false, "IN_APP", "vi-VN", jobSubjectVi,
                jobBodyVi, "TEXT", job, false));
        out.add(new NotificationTemplateDefinition(JOB_INCIDENTS, "REMINDER", false, "IN_APP", "en-US", jobSubjectEn,
                jobBodyEn, "TEXT", job, false));
        out.add(new NotificationTemplateDefinition(JOB_INCIDENTS, "REMINDER", false, "EMAIL", "vi-VN", jobSubjectVi,
                jobBodyVi + " {{deepLink}}", "TEXT", job, false));
        out.add(new NotificationTemplateDefinition(JOB_INCIDENTS, "REMINDER", false, "EMAIL", "en-US", jobSubjectEn,
                jobBodyEn + " {{deepLink}}", "TEXT", job, false));
        return out;
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(new SettingDefinition(SETTING_APPROVAL_DAYS, "INT", List.of(), 2,
                Set.of("TENANT", "LEGAL_ENTITY"), true, false,
                "Số ngày nhắc trước hạn phê duyệt bảng lương (0 = không nhắc)",
                "Days before the payroll approval deadline to remind payroll administrators (0 = off)"));
    }
}

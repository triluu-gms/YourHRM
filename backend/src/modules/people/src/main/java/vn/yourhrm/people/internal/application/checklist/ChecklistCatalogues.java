package vn.yourhrm.people.internal.application.checklist;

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
 * What the checklist and post-separation streams register with Core (BR-PPL-060/062/063/076): the reminder
 * notifications (in-app and e-mail; placeholders carry the employee number, the task title and dates only, never
 * personal data) and the reminder settings.
 */
@Component
public class ChecklistCatalogues implements NotificationTemplateCatalogue, SettingCatalogue {

    /** A task was assigned (checklist opened or task re-assigned). */
    public static final String EVENT_TASK_ASSIGNED = "hr.ChecklistTaskAssigned";
    /** A task falls due within the reminder lead. */
    public static final String EVENT_TASK_DUE = "hr.ChecklistTaskDue";
    /** A task is overdue (daily until done). */
    public static final String EVENT_TASK_OVERDUE = "hr.ChecklistTaskOverdue";
    /** A post-separation obligation is overdue (BR-PPL-076). */
    public static final String EVENT_OBLIGATION_OVERDUE = "hr.PostSeparationObligationOverdue";

    /** Days before the due date of the "due soon" reminder (0 = none). */
    public static final String SETTING_REMINDER_DAYS = "hr.checklist_reminder_days_before";
    /** Open an exit interview invitation automatically when a separation is scheduled. */
    public static final String SETTING_EXIT_INTERVIEW_AUTO = "hr.exit_interview_auto_invite";

    private static final Placeholder EMPLOYEE_NO = new Placeholder("employeeNo", Kind.TEXT);
    private static final Placeholder TASK = new Placeholder("taskTitle", Kind.TEXT);
    private static final Placeholder CHECKLIST = new Placeholder("checklistTitle", Kind.TEXT);
    private static final Placeholder DUE_DATE = new Placeholder("dueDate", Kind.DATE);
    private static final Placeholder OBLIGATION = new Placeholder("obligation", Kind.TEXT);

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        List<Placeholder> task = List.of(EMPLOYEE_NO, TASK, CHECKLIST, DUE_DATE);
        add(out, EVENT_TASK_ASSIGNED, task,
                "Đầu việc mới: {{taskTitle}}",
                "Bạn được giao đầu việc \"{{taskTitle}}\" trong {{checklistTitle}} của nhân viên {{employeeNo}}, "
                        + "hạn {{dueDate}}.",
                "New task: {{taskTitle}}",
                "You were assigned the task \"{{taskTitle}}\" of {{checklistTitle}} for employee {{employeeNo}}, "
                        + "due {{dueDate}}.");
        add(out, EVENT_TASK_DUE, task,
                "Sắp đến hạn: {{taskTitle}}",
                "Đầu việc \"{{taskTitle}}\" ({{checklistTitle}}, nhân viên {{employeeNo}}) đến hạn ngày {{dueDate}}.",
                "Task due soon: {{taskTitle}}",
                "The task \"{{taskTitle}}\" ({{checklistTitle}}, employee {{employeeNo}}) is due on {{dueDate}}.");
        add(out, EVENT_TASK_OVERDUE, task,
                "Quá hạn: {{taskTitle}}",
                "Đầu việc \"{{taskTitle}}\" ({{checklistTitle}}, nhân viên {{employeeNo}}) đã quá hạn từ ngày "
                        + "{{dueDate}}. Vui lòng hoàn thành hoặc cập nhật.",
                "Task overdue: {{taskTitle}}",
                "The task \"{{taskTitle}}\" ({{checklistTitle}}, employee {{employeeNo}}) was due on {{dueDate}}. "
                        + "Please complete or update it.");
        add(out, EVENT_OBLIGATION_OVERDUE, List.of(EMPLOYEE_NO, OBLIGATION, DUE_DATE),
                "Nghĩa vụ sau nghỉ việc quá hạn: {{obligation}}",
                "Nghĩa vụ \"{{obligation}}\" đối với người lao động đã nghỉ việc {{employeeNo}} đã quá hạn từ ngày "
                        + "{{dueDate}}.",
                "Post-separation obligation overdue: {{obligation}}",
                "The obligation \"{{obligation}}\" towards former employee {{employeeNo}} was due on {{dueDate}}.");
        return out;
    }

    private static void add(List<NotificationTemplateDefinition> out, String event, List<Placeholder> placeholders,
            String subjectVi, String bodyVi, String subjectEn, String bodyEn) {
        out.add(new NotificationTemplateDefinition(event, "REMINDER", false, "IN_APP", "vi-VN", subjectVi, bodyVi,
                "TEXT", placeholders, false));
        out.add(new NotificationTemplateDefinition(event, "REMINDER", false, "IN_APP", "en-US", subjectEn, bodyEn,
                "TEXT", placeholders, false));
        out.add(new NotificationTemplateDefinition(event, "REMINDER", false, "EMAIL", "vi-VN", subjectVi,
                bodyVi + " {{deepLink}}", "TEXT", placeholders, false));
        out.add(new NotificationTemplateDefinition(event, "REMINDER", false, "EMAIL", "en-US", subjectEn,
                bodyEn + " {{deepLink}}", "TEXT", placeholders, false));
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(
                new SettingDefinition(SETTING_REMINDER_DAYS, "INT", List.of(), 1, Set.of("TENANT", "LEGAL_ENTITY"),
                        false, false, "Số ngày trước hạn để nhắc đầu việc checklist (0 = không nhắc trước)",
                        "Days before the due date to remind about a checklist task (0 = no early reminder)"),
                new SettingDefinition(SETTING_EXIT_INTERVIEW_AUTO, "BOOL", List.of(), true,
                        Set.of("TENANT", "LEGAL_ENTITY"), false, false,
                        "Tự động mời phỏng vấn nghỉ việc (khảo sát không bắt buộc) khi lịch nghỉ việc được duyệt",
                        "Invite the leaver to the optional exit interview when the separation is scheduled"));
    }
}

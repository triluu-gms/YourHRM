package vn.yourhrm.attendance.internal.application.roster;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * Notifications of rosters and shift swaps (BR-ATT-017/019, Dev1 ta-p2), in-app and by e-mail, Vietnamese and English.
 * Placeholders are dates only; the roster or the request is behind the link (BR-CORE-074). The shift lead's decision
 * on a shift swap is Core's workflow notification and is not repeated here.
 */
@Component
public class RosterNotifications implements NotificationTemplateCatalogue {

    /** To the employee: a roster with their shifts was published. */
    public static final String ROSTER_PUBLISHED = "att.RosterPublished";
    /** To the employee: their published shifts changed (line changed, roster cancelled, shift swap approved). */
    public static final String ROSTER_CHANGED = "att.RosterChanged";
    /** To the colleague: an employee asks to swap shifts with them. */
    public static final String SHIFT_SWAP_REQUESTED = "att.ShiftSwapRequested";
    /** To the requester: the colleague declined the swap. */
    public static final String SHIFT_SWAP_DECLINED = "att.ShiftSwapDeclined";

    private static final Placeholder FROM = new Placeholder("fromDate", Kind.DATE);
    private static final Placeholder TO = new Placeholder("toDate", Kind.DATE);
    private static final Placeholder WORK_DATE = new Placeholder("workDate", Kind.DATE);

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        add(out, ROSTER_PUBLISHED, List.of(FROM, TO),
                "Đã công bố lịch phân ca {{fromDate}} - {{toDate}}",
                "Lịch phân ca của bạn từ {{fromDate}} đến {{toDate}} đã được công bố. Xem ca làm việc trong mục "
                        + "Lịch làm việc của tôi.",
                "Roster {{fromDate}} - {{toDate}} published",
                "Your roster from {{fromDate}} to {{toDate}} was published. See your shifts in My schedule.");
        add(out, ROSTER_CHANGED, List.of(FROM, TO),
                "Ca làm việc của bạn thay đổi ({{fromDate}} - {{toDate}})",
                "Ca làm việc đã công bố của bạn trong khoảng {{fromDate}} - {{toDate}} đã thay đổi. Xem lịch mới "
                        + "trong mục Lịch làm việc của tôi.",
                "Your shifts changed ({{fromDate}} - {{toDate}})",
                "Your published shifts between {{fromDate}} and {{toDate}} changed. See the new schedule in My "
                        + "schedule.");
        add(out, SHIFT_SWAP_REQUESTED, List.of(WORK_DATE),
                "Đồng nghiệp đề nghị đổi ca ngày {{workDate}}",
                "Một đồng nghiệp đề nghị đổi ca với bạn (ca ngày {{workDate}}). Vui lòng đồng ý hoặc từ chối trong "
                        + "mục Đổi ca.",
                "A colleague asks to swap shifts on {{workDate}}",
                "A colleague asks to swap shifts with you (shift of {{workDate}}). Please accept or decline it in "
                        + "Shift swaps.");
        add(out, SHIFT_SWAP_DECLINED, List.of(WORK_DATE),
                "Đề nghị đổi ca ngày {{workDate}} bị từ chối",
                "Đồng nghiệp đã từ chối đề nghị đổi ca ngày {{workDate}} của bạn. Ca làm việc giữ nguyên.",
                "Shift swap on {{workDate}} declined",
                "Your colleague declined your shift swap on {{workDate}}. Your shifts stay as they are.");
        return out;
    }

    private static void add(List<NotificationTemplateDefinition> out, String code, List<Placeholder> ph,
            String subjectVi, String bodyVi, String subjectEn, String bodyEn) {
        out.add(new NotificationTemplateDefinition(code, "WORKFLOW", false, "IN_APP", "vi-VN", subjectVi, bodyVi,
                "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(code, "WORKFLOW", false, "IN_APP", "en-US", subjectEn, bodyEn,
                "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(code, "WORKFLOW", false, "EMAIL", "vi-VN", subjectVi,
                bodyVi + " {{deepLink}}", "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(code, "WORKFLOW", false, "EMAIL", "en-US", subjectEn,
                bodyEn + " {{deepLink}}", "TEXT", ph, false));
    }
}

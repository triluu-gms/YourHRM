package vn.yourhrm.recruitment.internal.interview;

import java.util.ArrayList;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Settings and notification templates of the selection slice (interviews, scorecards, offers; BR-REC-035..037,
 * 045/046, P12/P13). Placeholders are the opening title, round, slot and version only: no candidate data and no amount
 * travels in a notification (BR-CORE-074); the record is behind the deep link. Panel tasks reach the panelists' Core
 * in-app inbox through these notifications (P13): Core has no generic task API outside workflows.
 */
@Component
public class SelectionCatalogues implements SettingCatalogue, NotificationTemplateCatalogue {

    /** Minutes before the start at which the panel and the candidate are reminded (BR-REC-035), JSON [1440, 60]. */
    public static final String SETTING_REMINDER_OFFSETS = "rec.interview_reminder_offsets_minutes";
    /** Hours after the end of an interview by which scorecards are due (BR-REC-037, default 24). */
    public static final String SETTING_SCORECARD_SLA_HOURS = "rec.scorecard_sla_hours";
    /** Panelists see the others' scorecards only after submitting their own (BR-REC-036, default true). */
    public static final String SETTING_SCORECARD_BLIND = "rec.scorecard_blind";
    /** Default validity of a sent offer in days (BR-REC-040/046, default 7). */
    public static final String SETTING_OFFER_EXPIRY_DAYS = "rec.offer_expiry_days";
    /**
     * C-07: an offer to a candidate under the legal minimum working age is refused unless the tenant allows minors'
     * offers with recorded legal conditions (default false).
     */
    public static final String SETTING_OFFER_ALLOW_UNDER_MIN_AGE = "rec.offer_allow_under_min_age";
    /**
     * Working hours inside which interview slots are proposed (BR-REC-033 "S", D-rec-dev3-06), JSON
     * {@code {"start":"08:00","end":"17:30"}} in local time; a request may still give its own day start / end.
     */
    public static final String SETTING_INTERVIEW_WORKING_HOURS = "rec.interview_working_hours";
    /** Hours before an assessment deadline at which the candidate is reminded once (BR-REC-038, default 24). */
    public static final String SETTING_ASSESSMENT_REMINDER_HOURS = "rec.assessment_reminder_hours";
    public static final LocalTime DEFAULT_DAY_START = LocalTime.of(8, 0);
    public static final LocalTime DEFAULT_DAY_END = LocalTime.of(17, 30);

    public static final String INTERVIEW_SCHEDULED = "rec.InterviewScheduled";
    /**
     * Candidate message only (no panel notification): slots were proposed and the candidate is invited to pick one
     * through the portal ({@code {{portalLink}}}); template code {@code INTERVIEW_SLOTS_PROPOSED}, distinct from the
     * confirmation {@code INTERVIEW_SCHEDULED} (D-rec-r2-dev3-06).
     */
    public static final String INTERVIEW_SLOTS_PROPOSED = "rec.InterviewSlotsProposed";
    public static final String INTERVIEW_RESCHEDULED = "rec.InterviewRescheduled";
    public static final String INTERVIEW_CANCELLED = "rec.InterviewCancelled";
    public static final String INTERVIEW_REMINDER = "rec.InterviewReminder";
    public static final String SCORECARD_OVERDUE = "rec.ScorecardOverdue";
    public static final String OFFER_RESPONDED = "rec.OfferResponded";
    public static final String OFFER_EXPIRED = "rec.OfferExpired";

    private static final Placeholder OPENING = new Placeholder("opening", Kind.TEXT);
    private static final Placeholder ROUND = new Placeholder("round", Kind.NUMBER);
    private static final Placeholder STARTS = new Placeholder("startsAt", Kind.TEXT);
    private static final Placeholder OFFER_VERSION = new Placeholder("offerVersion", Kind.NUMBER);
    private static final Placeholder RESPONSE = new Placeholder("response", Kind.TEXT);

    private final Settings settings;
    private final BusinessClock clock;

    public SelectionCatalogues(Settings settings, BusinessClock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public List<SettingDefinition> settings() {
        Set<String> levels = Set.of("TENANT", "LEGAL_ENTITY");
        return List.of(
                new SettingDefinition(SETTING_REMINDER_OFFSETS, "JSON", List.of(), List.of(1440, 60), levels, false,
                        false, "Nhắc lịch phỏng vấn trước giờ bắt đầu (phút)",
                        "Interview reminders before the start (minutes)"),
                new SettingDefinition(SETTING_SCORECARD_SLA_HOURS, "INT", List.of(), 24, levels, false, false,
                        "Hạn nộp phiếu đánh giá sau buổi phỏng vấn (giờ)",
                        "Scorecards are due this many hours after the interview"),
                new SettingDefinition(SETTING_SCORECARD_BLIND, "BOOL", List.of(), true, levels, false, false,
                        "Người phỏng vấn chỉ xem phiếu của người khác sau khi nộp phiếu của mình",
                        "Panelists see the other scorecards only after submitting their own"),
                new SettingDefinition(SETTING_OFFER_EXPIRY_DAYS, "INT", List.of(), 7, levels, false, false,
                        "Thời hạn trả lời thư mời nhận việc (ngày)", "Days a candidate has to answer an offer"),
                new SettingDefinition(SETTING_OFFER_ALLOW_UNDER_MIN_AGE, "BOOL", List.of(), false, levels, false,
                        false, "Cho phép mời nhận việc người chưa đủ tuổi lao động tối thiểu (phải ghi nhận điều kiện"
                                + " pháp lý)",
                        "Allow offers to candidates under the minimum working age (legal conditions recorded)"),
                new SettingDefinition(SETTING_INTERVIEW_WORKING_HOURS, "JSON", List.of(),
                        Map.of("start", "08:00", "end", "17:30"), levels, false, false,
                        "Giờ làm việc dùng để đề xuất khung giờ phỏng vấn (giờ địa phương)",
                        "Working hours used to propose interview slots (local time)"),
                new SettingDefinition(SETTING_ASSESSMENT_REMINDER_HOURS, "INT", List.of(), 24, levels, false, false,
                        "Nhắc ứng viên trước hạn làm bài đánh giá (giờ; 0 = không nhắc)",
                        "Remind the candidate this many hours before an assessment deadline (0 = no reminder)"));
    }

    // ------------------------------------------------------------------------------------------------ setting reads

    public List<Integer> reminderOffsets(UUID legalEntityId) {
        Object v = value(SETTING_REMINDER_OFFSETS, legalEntityId);
        List<Integer> out = new ArrayList<>();
        if (v instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Number n && n.intValue() > 0) {
                    out.add(n.intValue());
                }
            }
        }
        return out;
    }

    public int scorecardSlaHours(UUID legalEntityId) {
        return value(SETTING_SCORECARD_SLA_HOURS, legalEntityId) instanceof Number n ? n.intValue() : 24;
    }

    public boolean scorecardsBlind(UUID legalEntityId) {
        return !(value(SETTING_SCORECARD_BLIND, legalEntityId) instanceof Boolean b) || b;
    }

    public int offerExpiryDays(UUID legalEntityId) {
        return value(SETTING_OFFER_EXPIRY_DAYS, legalEntityId) instanceof Number n ? n.intValue() : 7;
    }

    public boolean allowUnderMinimumAge(UUID legalEntityId) {
        return value(SETTING_OFFER_ALLOW_UNDER_MIN_AGE, legalEntityId) instanceof Boolean b && b;
    }

    /**
     * The working hours {@code [start, end)} of the legal entity for slot proposals; 08:00-17:30 when the setting is
     * missing or not a valid pair with the start before the end.
     */
    public LocalTime[] interviewWorkingHours(UUID legalEntityId) {
        LocalTime[] fallback = {DEFAULT_DAY_START, DEFAULT_DAY_END};
        if (!(value(SETTING_INTERVIEW_WORKING_HOURS, legalEntityId) instanceof Map<?, ?> m)) {
            return fallback;
        }
        try {
            LocalTime start = LocalTime.parse(String.valueOf(m.get("start")));
            LocalTime end = LocalTime.parse(String.valueOf(m.get("end")));
            return start.isBefore(end) ? new LocalTime[] {start, end} : fallback;
        } catch (DateTimeParseException e) {
            return fallback;
        }
    }

    /** Hours before an assessment deadline for the candidate's reminder; 0 or less: no reminder. */
    public int assessmentReminderHours(UUID legalEntityId) {
        return value(SETTING_ASSESSMENT_REMINDER_HOURS, legalEntityId) instanceof Number n ? n.intValue() : 24;
    }

    private Object value(String key, UUID legalEntityId) {
        try {
            return settings.value(key, new Settings.Scope(legalEntityId, null), clock.today());
        } catch (RuntimeException e) {
            return null; // not registered yet: the documented default applies
        }
    }

    // ------------------------------------------------------------------------------------------------ templates

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        add(out, INTERVIEW_SCHEDULED, "WORKFLOW", List.of(OPENING, ROUND, STARTS),
                "Lịch phỏng vấn vòng {{round}}: {{opening}}",
                "Bạn được mời tham gia hội đồng phỏng vấn vòng {{round}} cho vị trí {{opening}} lúc {{startsAt}}. Vui "
                        + "lòng xác nhận tham dự và nộp phiếu đánh giá sau buổi phỏng vấn.",
                "Interview round {{round}}: {{opening}}",
                "You are on the interview panel of round {{round}} for {{opening}} at {{startsAt}}. Please confirm "
                        + "and submit your scorecard after the interview.");
        add(out, INTERVIEW_RESCHEDULED, "WORKFLOW", List.of(OPENING, ROUND, STARTS),
                "Đổi lịch phỏng vấn vòng {{round}}: {{opening}}",
                "Buổi phỏng vấn vòng {{round}} cho vị trí {{opening}} đã được dời sang {{startsAt}}.",
                "Interview round {{round}} rescheduled: {{opening}}",
                "The interview of round {{round}} for {{opening}} moved to {{startsAt}}.");
        add(out, INTERVIEW_CANCELLED, "WORKFLOW", List.of(OPENING, ROUND),
                "Hủy phỏng vấn vòng {{round}}: {{opening}}",
                "Buổi phỏng vấn vòng {{round}} cho vị trí {{opening}} đã bị hủy.",
                "Interview round {{round}} cancelled: {{opening}}",
                "The interview of round {{round}} for {{opening}} was cancelled.");
        add(out, INTERVIEW_REMINDER, "REMINDER", List.of(OPENING, ROUND, STARTS),
                "Nhắc lịch phỏng vấn lúc {{startsAt}}",
                "Nhắc bạn buổi phỏng vấn vòng {{round}} cho vị trí {{opening}} lúc {{startsAt}}.",
                "Interview at {{startsAt}}",
                "Reminder: interview round {{round}} for {{opening}} at {{startsAt}}.");
        add(out, SCORECARD_OVERDUE, "REMINDER", List.of(OPENING, ROUND),
                "Phiếu đánh giá phỏng vấn quá hạn: {{opening}}",
                "Bạn chưa nộp phiếu đánh giá cho buổi phỏng vấn vòng {{round}} vị trí {{opening}}. Vui lòng nộp phiếu.",
                "Overdue interview scorecard: {{opening}}",
                "Your scorecard for interview round {{round}} for {{opening}} is overdue. Please submit it.");
        add(out, OFFER_RESPONDED, "WORKFLOW", List.of(OPENING, OFFER_VERSION, RESPONSE),
                "Ứng viên đã phản hồi thư mời: {{opening}}",
                "Ứng viên đã phản hồi thư mời nhận việc (phiên bản {{offerVersion}}) vị trí {{opening}}: {{response}}.",
                "Candidate answered the offer: {{opening}}",
                "The candidate answered the offer (version {{offerVersion}}) for {{opening}}: {{response}}.");
        add(out, OFFER_EXPIRED, "REMINDER", List.of(OPENING, OFFER_VERSION),
                "Thư mời nhận việc đã hết hạn: {{opening}}",
                "Thư mời nhận việc (phiên bản {{offerVersion}}) vị trí {{opening}} đã hết hạn mà ứng viên chưa trả lời.",
                "Offer expired: {{opening}}",
                "The offer (version {{offerVersion}}) for {{opening}} expired without an answer.");
        return out;
    }

    private static void add(List<NotificationTemplateDefinition> out, String code, String category,
            List<Placeholder> ph, String subjectVi, String bodyVi, String subjectEn, String bodyEn) {
        out.add(new NotificationTemplateDefinition(code, category, false, "IN_APP", "vi-VN", subjectVi, bodyVi,
                "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(code, category, false, "IN_APP", "en-US", subjectEn, bodyEn,
                "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(code, category, false, "EMAIL", "vi-VN", subjectVi,
                bodyVi + " {{deepLink}}", "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(code, category, false, "EMAIL", "en-US", subjectEn,
                bodyEn + " {{deepLink}}", "TEXT", ph, false));
    }
}

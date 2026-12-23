package vn.yourhrm.attendance.internal.application.signoff;

import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;

/**
 * Settings of timesheet confirmation (BR-ATT-077), manager sign-off (BR-ATT-078) and the escalation before the close
 * (BR-ATT-084), per legal entity, effective-dated.
 */
@Component
public class SignoffCatalogues implements SettingCatalogue {

    /** BR-ATT-077: employees may confirm / dispute their monthly timesheet in ESS. */
    public static final String SETTING_CONFIRM_ENABLED = "att.timesheet_confirm_enabled";
    /** BR-ATT-077: days after the period end during which they may (0 = until the period is closed). */
    public static final String SETTING_CONFIRM_WINDOW_DAYS = "att.timesheet_confirm_window_days";
    /** BR-ATT-078: every org unit with days in the period must be signed off before HR closes it. */
    public static final String SETTING_SIGNOFF_REQUIRED = "att.timesheet_signoff_required";
    /** BR-ATT-084: escalate requests still pending this many days before the close deadline (0 = off). */
    public static final String SETTING_ESCALATE_DAYS_BEFORE_CLOSE = "att.escalate_days_before_close";
    /** BR-ATT-084: and only those pending for at least this many days. */
    public static final String SETTING_ESCALATE_MIN_PENDING_DAYS = "att.escalate_min_pending_days";

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<SettingDefinition> settings() {
        Set<String> levels = Set.of("TENANT", "LEGAL_ENTITY");
        return List.of(
                new SettingDefinition(SETTING_CONFIRM_ENABLED, "BOOL", List.of(), false, levels, true, false,
                        "Nhân viên xác nhận bảng công tháng trên ESS",
                        "Employees confirm their monthly timesheet in ESS"),
                new SettingDefinition(SETTING_CONFIRM_WINDOW_DAYS, "INT", List.of(), 5, levels, true, false,
                        "Số ngày sau cuối kỳ nhân viên được xác nhận bảng công (0 = đến khi chốt kỳ)",
                        "Days after the period end to confirm the timesheet (0 = until the period is closed)"),
                new SettingDefinition(SETTING_SIGNOFF_REQUIRED, "BOOL", List.of(), false, levels, true, false,
                        "Quản lý phải ký duyệt bảng công của đơn vị trước khi HR chốt kỳ",
                        "Managers sign off their unit's timesheets before HR closes the period"),
                new SettingDefinition(SETTING_ESCALATE_DAYS_BEFORE_CLOSE, "INT", List.of(), 0, levels, true, false,
                        "Leo thang yêu cầu chờ duyệt khi còn số ngày này trước hạn chốt kỳ (0 = tắt)",
                        "Escalate pending requests this many days before the close deadline (0 = off)"),
                new SettingDefinition(SETTING_ESCALATE_MIN_PENDING_DAYS, "INT", List.of(), 2, levels, true, false,
                        "Chỉ leo thang yêu cầu đã chờ ít nhất số ngày này",
                        "Escalate only requests pending at least this many days"));
    }
}

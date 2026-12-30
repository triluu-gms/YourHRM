package vn.yourhrm.payroll.internal.application.payslip;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Payslip settings registered with Core (BR-PAY-101, US-PAY-094, decision P15-02): when payslips of an approved run are
 * published, as days relative to the pay date and a time of day (Asia/Ho_Chi_Minh), per tenant or legal entity.
 * Also the step-up accepted for the payslip password (US-PAY-095, P15-03). Company policy, not legal values.
 */
@Component
public class PayslipSettings implements SettingCatalogue {

    /** Days after (negative: before) the pay date the payslips are published. */
    public static final String PUBLISH_OFFSET_DAYS = "pay.payslip_publish_offset_days";
    /** Time of day (HH:mm, Vietnam time) the payslips are published. */
    public static final String PUBLISH_TIME = "pay.payslip_publish_time";

    /** acr (or amr) values accepted as step-up authentication for sensitive ESS actions (PDF password, PIT authorisation). */
    public static final String STEP_UP_ACR = "pay.payslip_step_up_acr_values";
    /** Maximum age in seconds of the step-up authentication ({@code auth_time}) for a sensitive ESS action. */
    public static final String STEP_UP_MAX_AGE = "pay.payslip_step_up_max_age_seconds";

    /**
     * When opening the employee's own payslips needs a fresh step-up (BR-SAAS-077, SAAS-P2C-12): {@code PWA} (default)
     * when the request comes from the installed app ({@code X-Yhrm-Client: pwa}), {@code ALWAYS} for every ESS
     * client, {@code NEVER} to switch it off.
     */
    public static final String VIEW_STEP_UP = "pay.payslip_view_step_up";
    public static final List<String> VIEW_STEP_UP_MODES = List.of("NEVER", "PWA", "ALWAYS");

    /** Attach the password-protected PDF to the e-mail (false: link-only, the e-mail is a notice with an ESS link). */
    public static final String EMAIL_ATTACHMENT = "pay.payslip_email_attachment";

    static final LocalTime DEFAULT_TIME = LocalTime.of(8, 0);

    private final ObjectProvider<Settings> settings;

    PayslipSettings(ObjectProvider<Settings> settings) {
        this.settings = settings;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(
                new SettingDefinition(PUBLISH_OFFSET_DAYS, "INT", List.of(), 0, Set.of("TENANT", "LEGAL_ENTITY"),
                        false, false, "Số ngày so với ngày trả lương để phát hành phiếu lương (âm = trước ngày trả)",
                        "Days relative to the pay date the payslips are published (negative = before)"),
                new SettingDefinition(PUBLISH_TIME, "TEXT", List.of(), "08:00", Set.of("TENANT", "LEGAL_ENTITY"),
                        false, false, "Giờ phát hành phiếu lương trong ngày (HH:mm, giờ Việt Nam)",
                        "Time of day the payslips are published (HH:mm, Vietnam time)"),
                new SettingDefinition(EMAIL_ATTACHMENT, "BOOL", List.of(), true, Set.of("TENANT", "LEGAL_ENTITY"),
                        false, false,
                        "Đính kèm PDF phiếu lương có mật khẩu vào e-mail (tắt: chỉ gửi thông báo kèm liên kết ESS)",
                        "Attach the password-protected payslip PDF to the e-mail (off: notice with an ESS link only)"),
                new SettingDefinition(STEP_UP_ACR, "JSON", List.of(), List.of("step-up", "mfa"), Set.of("TENANT"),
                        false, false,
                        "Giá trị acr của phiên xác thực tăng cường được chấp nhận cho thao tác ESS nhạy cảm của Payroll (mật khẩu phiếu lương, ủy quyền quyết toán thuế)",
                        "acr values accepted as step-up authentication for sensitive Payroll ESS actions (payslip password, PIT finalisation authorisation)"),
                new SettingDefinition(VIEW_STEP_UP, "ENUM", VIEW_STEP_UP_MODES, "PWA", Set.of("TENANT"), false,
                        false,
                        "Xác thực lại khi nhân viên mở phiếu lương của mình: PWA = chỉ trên ứng dụng cài đặt, ALWAYS = mọi nơi, NEVER = tắt",
                        "Re-authentication when employees open their own payslips: PWA = installed app only, ALWAYS = every client, NEVER = off"),
                new SettingDefinition(STEP_UP_MAX_AGE, "INT", List.of(), 300, Set.of("TENANT"), false, false,
                        "Thời gian tối đa (giây) từ lần xác thực tăng cường đến thao tác ESS nhạy cảm của Payroll",
                        "Maximum age in seconds of the step-up authentication for a sensitive Payroll ESS action"));
    }

    /** Whether the payslips of the legal entity may be e-mailed as an attachment (else link-only). */
    public boolean attachmentEnabled(UUID legalEntityId, LocalDate on) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return true;
        }
        try {
            return s.booleanValue(EMAIL_ATTACHMENT, new Settings.Scope(legalEntityId, null), on);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** The publication instant of a payslip paid on {@code payDate} by the legal entity. */
    public Instant publishAt(UUID legalEntityId, LocalDate payDate) {
        long offset = 0;
        LocalTime time = DEFAULT_TIME;
        Settings s = settings.getIfAvailable();
        if (s != null) {
            Settings.Scope scope = new Settings.Scope(legalEntityId, null);
            try {
                offset = s.longValue(PUBLISH_OFFSET_DAYS, scope, payDate);
            } catch (RuntimeException e) {
                offset = 0;
            }
            try {
                String t = s.stringValue(PUBLISH_TIME, scope, payDate);
                time = t == null || t.isBlank() ? DEFAULT_TIME : LocalTime.parse(t.strip());
            } catch (RuntimeException e) {
                time = DEFAULT_TIME;
            }
        }
        return payDate.plusDays(offset).atTime(time).atZone(BusinessClock.VIETNAM).toInstant();
    }
}

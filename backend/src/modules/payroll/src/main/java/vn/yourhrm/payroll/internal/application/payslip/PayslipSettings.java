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
 * Company policy, not legal values.
 */
@Component
public class PayslipSettings implements SettingCatalogue {

    /** Days after (negative: before) the pay date the payslips are published. */
    public static final String PUBLISH_OFFSET_DAYS = "pay.payslip_publish_offset_days";
    /** Time of day (HH:mm, Vietnam time) the payslips are published. */
    public static final String PUBLISH_TIME = "pay.payslip_publish_time";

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
                        "Time of day the payslips are published (HH:mm, Vietnam time)"));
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

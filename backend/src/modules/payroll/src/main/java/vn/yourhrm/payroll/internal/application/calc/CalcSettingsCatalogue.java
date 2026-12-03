package vn.yourhrm.payroll.internal.application.calc;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;

/**
 * Settings of the calculation kernel registered with Core (BR-PAY-025): the company's overtime multipliers per base
 * category, in percent ({@code {"OT-WD": 160}}); a category without one, or one below the legal floor, is paid at the
 * floor of the legal pack; whether the legal entity pays KPCĐ; the rounding of net pay (US-PAY-013, mode HALF_UP / DOWN /
 * UP / HALF_EVEN and unit 1 / 10 / 100 / 1000 VND). Per legal entity, effective-dated.
 */
@Component
class CalcSettingsCatalogue implements SettingCatalogue {

    static final String OT_MULTIPLIER_PCT = "pay.ot_multiplier_pct";
    static final String KPCD_APPLIES = "pay.kpcd_applies";
    /** BR-PAY-093: order of the deduction types when the net pay is not enough (JSON list of order types). */
    static final String DEDUCTION_PRIORITY = "pay.deduction_priority";
    static final String NET_PAY_ROUNDING = "pay.net_pay_rounding";

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(new SettingDefinition(OT_MULTIPLIER_PCT, "JSON", List.of(), Map.of(),
                Set.of("TENANT", "LEGAL_ENTITY"), true, false,
                "Hệ số làm thêm giờ của công ty theo loại (%), ví dụ {\"OT-WD\": 160}; không thấp hơn mức luật định",
                "Company overtime multipliers by category (%), e.g. {\"OT-WD\": 160}; never below the legal floor"),
                new SettingDefinition(KPCD_APPLIES, "BOOL", List.of(), true, Set.of("TENANT", "LEGAL_ENTITY"), true,
                        false, "Pháp nhân đóng kinh phí công đoàn (KPCĐ) trên quỹ lương đóng BHXH",
                        "The legal entity pays the trade-union fund (KPCĐ) on the SI salary fund"),
                new SettingDefinition(DEDUCTION_PRIORITY, "JSON", List.of(), List.of("STATUTORY", "COURT_ORDER",
                        "DAMAGE_COMPENSATION", "ADVANCE", "LOAN", "OTHER"), Set.of("TENANT", "LEGAL_ENTITY"), true,
                        false, "Thứ tự ưu tiên các loại khấu trừ khi lương thực nhận không đủ",
                        "Order of the deduction types when the net pay is not enough (BR-PAY-093)"),
                new SettingDefinition(NET_PAY_ROUNDING, "JSON", List.of(), Map.of(), Set.of("TENANT", "LEGAL_ENTITY"),
                        true, false,
                        "Làm tròn số thực lĩnh, ví dụ {\"mode\": \"HALF_UP\", \"unit\": 1000}; trống = không làm tròn",
                        "Net pay rounding, e.g. {\"mode\": \"HALF_UP\", \"unit\": 1000}; empty = none"));
    }
}

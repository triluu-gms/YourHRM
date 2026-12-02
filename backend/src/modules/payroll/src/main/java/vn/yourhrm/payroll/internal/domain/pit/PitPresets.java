package vn.yourhrm.payroll.internal.domain.pit;

import java.util.List;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;

/**
 * The partially PIT-exempt allowances set up for a tenant on request (BR-PAY-003, US-PAY-012). Codes are stable:
 * People salary records refer to them ({@code hr.salary_record_allowance}, soft, by code; sample data uses
 * {@code ALW_LUNCH}). Statutory presets carry an LPS cap key; company-policy presets get their cap amount from the
 * tenant (the company's quy chế), which only the tenant can know.
 */
public final class PitPresets {

    private PitPresets() {
    }

    /**
     * One preset.
     *
     * @param capKey            LPS key of a statutory cap; null for a company-policy cap
     * @param capPeriod         the cap period
     * @param contractAllowance whether People salary records may carry it (IF-PAY-P-01)
     */
    public record Preset(String code, String nameVi, String nameEn, String capKey, PitCapPeriod capPeriod,
            boolean contractAllowance) {

        public boolean companyPolicy() {
            return capKey == null;
        }
    }

    public static final List<Preset> ALL = List.of(
            new Preset("ALW_LUNCH", "Phụ cấp ăn giữa ca", "Meal allowance", PitCapKeys.MEAL_MONTHLY,
                    PitCapPeriod.MONTH, true),
            new Preset("ALW_UNIFORM", "Trang phục (chi bằng tiền)", "Uniform allowance (cash)",
                    PitCapKeys.UNIFORM_YEARLY, PitCapPeriod.YEAR, false),
            new Preset("ALW_HOUSING", "Tiền nhà ở", "Housing", PitCapKeys.HOUSING_TAXABLE_MAX_PCT,
                    PitCapPeriod.MONTH, true),
            new Preset("ALW_PHONE", "Phụ cấp điện thoại (khoán theo quy chế)", "Phone allowance (company policy)",
                    null, PitCapPeriod.MONTH, true),
            new Preset("ALW_FUEL", "Phụ cấp xăng xe (khoán theo quy chế)", "Fuel allowance (company policy)", null,
                    PitCapPeriod.MONTH, true),
            new Preset("ALW_TRAVEL", "Công tác phí (khoán theo quy chế)", "Business travel allowance (company policy)",
                    null, PitCapPeriod.MONTH, false));

    public static Preset byCode(String code) {
        return ALL.stream().filter(p -> p.code().equals(code)).findFirst().orElse(null);
    }
}

package vn.yourhrm.payroll.internal.domain.formula;

import java.util.Set;

/**
 * The YTD balance codes a formula may read with {@code YTD("CODE")} ({@code pay.ytd_balance.balance_code}): the
 * statutory totals below, plus the code of any pay component (its own year-to-date, for example the uniform allowance
 * whose PIT cap is yearly, BR-PAY-003).
 */
public final class YtdCodes {

    public static final Set<String> TOTALS = Set.of("GROSS", "TAXABLE", "ASSESSABLE", "PIT_WITHHELD", "NET",
            "FAMILY_DEDUCTION", "SI_EE", "HI_EE", "UI_EE", "SI_ER", "HI_ER", "UI_ER", "OA_OD_ER", "TU_ER", "TU_EE",
            "UNIFORM_EXEMPT_YTD", "EXEMPT", "OTHER_DEDUCTION");

    private YtdCodes() {
    }
}

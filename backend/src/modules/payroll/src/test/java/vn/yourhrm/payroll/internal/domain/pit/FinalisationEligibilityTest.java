package vn.yourhrm.payroll.internal.domain.pit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.pit.FinalisationEligibility.Facts;
import vn.yourhrm.payroll.internal.domain.pit.FinalisationEligibility.Result;

class FinalisationEligibilityTest {

    static final LocalDate AS_OF = LocalDate.of(2027, 2, 15);

    private static Facts facts(String residency, String type, String start, String end, String status,
            String endDate, boolean otherLe, String declaration, boolean override) {
        return new Facts(residency, type, start == null ? null : LocalDate.parse(start),
                end == null ? null : LocalDate.parse(end), 3, status, LocalDate.of(2025, 3, 1),
                endDate == null ? null : LocalDate.parse(endDate), AS_OF, otherLe, declaration, override);
    }

    @Test
    void residentWithIndefiniteContractStillEmployedIsEligible() {
        Result r = FinalisationEligibility.evaluate(facts("RESIDENT", "INDEFINITE", "2025-03-01", null, "ACTIVE",
                null, false, "CASUAL_WITHHELD_WITHIN_LIMIT", false));
        assertThat(r.eligible()).isTrue();
        assertThat(r.reasons()).isEmpty();
        assertThat(r.reasonText()).isNull();
    }

    @Test
    void contractTermOfExactlyThreeMonthsQualifies() {
        assertThat(FinalisationEligibility.evaluate(facts("RESIDENT", "DEFINITE", "2026-11-01", "2027-01-31",
                "ACTIVE", null, false, null, false)).eligible()).isTrue();
        assertThat(FinalisationEligibility.evaluate(facts("RESIDENT", "DEFINITE", "2026-11-01", "2027-01-30",
                "ACTIVE", null, false, null, false)).reasons()).containsExactly("CONTRACT_LT_3M");
        assertThat(FinalisationEligibility.evaluate(facts("RESIDENT", "SERVICE", null, null, "ACTIVE", null, false,
                null, false)).reasons()).containsExactly("CONTRACT_LT_3M");
    }

    @Test
    void everyReasonIsListedAndOnlyUndecidableOnesCanBeOverridden() {
        Result r = FinalisationEligibility.evaluate(facts("NON_RESIDENT", null, null, null, "TERMINATED",
                "2026-12-31", true, "OTHER", false));
        assertThat(r.eligible()).isFalse();
        assertThat(r.reasons()).containsExactly("NON_RESIDENT", "CONTRACT_UNKNOWN", "NOT_EMPLOYED_AT_FINALISATION",
                "OTHER_EMPLOYER_IN_YEAR", "OTHER_INCOME");
        assertThat(r.reasonText()).isEqualTo(
                "NON_RESIDENT,CONTRACT_UNKNOWN,NOT_EMPLOYED_AT_FINALISATION,OTHER_EMPLOYER_IN_YEAR,OTHER_INCOME");

        Result transfer = FinalisationEligibility.evaluate(facts("RESIDENT", "DEFINITE", null, null, "ACTIVE", null,
                true, "NONE", true));
        assertThat(transfer.eligible()).isTrue();
        Result stillOut = FinalisationEligibility.evaluate(facts("RESIDENT", "INDEFINITE", null, null, "ACTIVE",
                "2027-01-31", true, "NONE", true));
        assertThat(stillOut.reasons()).containsExactly("NOT_EMPLOYED_AT_FINALISATION");
    }

    @Test
    void employedOnTheDayOfFinalisationCounts() {
        assertThat(FinalisationEligibility.evaluate(facts("RESIDENT", "INDEFINITE", null, null, "ACTIVE",
                "2027-02-15", false, null, false)).eligible()).isTrue();
        assertThat(FinalisationEligibility.evaluate(facts("RESIDENT", "INDEFINITE", null, null, "ACTIVE",
                "2027-02-14", false, null, false)).reasons()).containsExactly("NOT_EMPLOYED_AT_FINALISATION");
    }
}

package vn.yourhrm.payroll.internal.domain.payslip;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipPasswordPolicy.Identifiers;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipPasswordPolicy.Violation;

class PayslipPasswordPolicyTest {

    static final Identifiers IDS = new Identifiers(LocalDate.of(1990, 3, 15), "079090001234", "8012345678",
            List.of("NV-0042", "E7"));

    @Test
    void acceptsAPasswordUnrelatedToTheEmployee() {
        assertThat(PayslipPasswordPolicy.check("Sóng-biển#2027", IDS)).isEmpty();
        assertThat(PayslipPasswordPolicy.check("correct horse battery", IDS)).isEmpty();
    }

    @Test
    void lengthRules() {
        assertThat(PayslipPasswordPolicy.check("Ab#1234", IDS)).containsExactly(Violation.TOO_SHORT);
        assertThat(PayslipPasswordPolicy.check("", IDS)).containsExactly(Violation.TOO_SHORT);
        assertThat(PayslipPasswordPolicy.check(null, IDS)).containsExactly(Violation.TOO_SHORT);
        assertThat(PayslipPasswordPolicy.check("x".repeat(65), IDS)).containsExactly(Violation.TOO_LONG);
        assertThat(PayslipPasswordPolicy.check(" padded-pass ", IDS)).containsExactly(Violation.BLANK_CHARACTERS);
    }

    @Test
    void refusesTheBirthDateInTheUsualWritings() {
        for (String p : List.of("15031990", "abc150390", "19900315x", "900315ab", "03151990", "15/03/1990!",
                "15-03-90zz", "1990.03.15")) {
            assertThat(PayslipPasswordPolicy.check(p, IDS)).as(p).contains(Violation.BIRTH_DATE);
        }
        assertThat(PayslipPasswordPolicy.check("15031991xx", IDS)).doesNotContain(Violation.BIRTH_DATE);
    }

    @Test
    void refusesIdentifiersInFullOrByTheirLastDigits() {
        assertThat(PayslipPasswordPolicy.check("079090001234", IDS)).contains(Violation.NATIONAL_ID);
        assertThat(PayslipPasswordPolicy.check("pw001234pw", IDS)).contains(Violation.NATIONAL_ID);
        assertThat(PayslipPasswordPolicy.check("8012345678", IDS)).contains(Violation.TAX_CODE);
        assertThat(PayslipPasswordPolicy.check("Tax345678!", IDS)).contains(Violation.TAX_CODE);
        assertThat(PayslipPasswordPolicy.check("my nv 0042 pass", IDS)).contains(Violation.EMPLOYEE_NO);
        // two-character employee numbers are too common to refuse as fragments
        assertThat(PayslipPasswordPolicy.check("e7e7e7e7e7", IDS)).isEmpty();
    }

    @Test
    void unknownIdentifiersOnlyCheckTheLength() {
        assertThat(PayslipPasswordPolicy.check("15031990", new Identifiers(null, null, null, null))).isEmpty();
        assertThat(PayslipPasswordPolicy.check("15031990", null)).isEmpty();
    }
}

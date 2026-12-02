package vn.yourhrm.shared.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.yourhrm.shared.expression.YflTestSupport.assertCalcError;
import static vn.yourhrm.shared.expression.YflTestSupport.assertError;
import static vn.yourhrm.shared.expression.YflTestSupport.assertNum;
import static vn.yourhrm.shared.expression.YflTestSupport.eval;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** US-PAY-003: every generic function, with its edge cases and its type errors. */
class StandardFunctionsTest {

    @Test
    void ifEvaluatesOnlyTheChosenBranch() {
        assertNum("IF(1 < 2, 10, 20)", "10");
        assertNum("IF(1 > 2, 10, 20)", "20");
        assertNum("IF(TRUE, 1, 1 / 0)", "1");                 // the other branch is never evaluated
        assertThat(YflTestSupport.compile("IF(TRUE, 1, 2.5)").type()).isEqualTo(YflType.DECIMAL);
        assertError("IF(1, 2, 3)", "YFL-TYP-003");
        assertError("IF(TRUE, 1, \"a\")", "YFL-TYP-006");
        assertError("IF(TRUE, 1)", "YFL-TYP-002");
    }

    @Test
    void caseMatchesWithDefaultAndFailsWithoutOne() {
        assertNum("CASE(2, 1, 10, 2, 20, 99)", "20");
        assertNum("CASE(7, 1, 10, 2, 20, 99)", "99");
        assertNum("CASE(\"B\", \"A\", 1, \"B\", 2)", "2");
        assertNum("CASE(2.0, 2, 5)", "5");                    // numeric match by value, not scale
        assertNum("CASE(1, 1, 5, 2, 1 / 0)", "5");             // lazy
        assertCalcError("CASE(3, 1, 10, 2, 20)", "NO_CASE_MATCH");
        assertError("CASE(1, \"a\", 2)", "YFL-TYP-003");
        assertError("CASE(1, 1, 2, 2, \"x\")", "YFL-TYP-006");
        assertError("CASE(1, 2)", "YFL-TYP-002");
    }

    @Test
    void andOrShortCircuitAndNotNegates() {
        assertThat(eval("AND(TRUE, TRUE)")).isEqualTo(true);
        assertThat(eval("AND(TRUE, FALSE, 1 / 0 > 0)")).isEqualTo(false);
        assertThat(eval("OR(FALSE, TRUE, 1 / 0 > 0)")).isEqualTo(true);
        assertThat(eval("OR(FALSE, FALSE)")).isEqualTo(false);
        assertThat(eval("NOT(FALSE)")).isEqualTo(true);
        assertError("AND(1)", "YFL-TYP-003");
        assertError("NOT(1)", "YFL-TYP-003");
    }

    @Test
    void minMaxAbs() {
        assertNum("MIN(3, 1.5, 2)", "1.5");
        assertNum("MAX(-3, -1, -2)", "-1");
        assertNum("ABS(-7.25)", "7.25");
        assertThat(YflTestSupport.compile("MIN(1, 2)").type()).isEqualTo(YflType.INTEGER);
        assertThat(YflTestSupport.compile("MIN(1, 2.0)").type()).isEqualTo(YflType.DECIMAL);
        assertError("MAX(1, TRUE)", "YFL-TYP-003");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ROUND(2.5, 0, \"HALF_UP\")       | 3",
            "ROUND(2.5, 0, \"HALF_EVEN\")     | 2",
            "ROUND(3.5, 0, \"HALF_EVEN\")     | 4",
            "ROUND(-2.5, 0, \"HALF_UP\")      | -3",
            "ROUND(2.9, 0, \"DOWN\")          | 2",
            "ROUND(-2.9, 0, \"DOWN\")         | -2",
            "ROUND(2.1, 0, \"UP\")            | 3",
            "ROUND(-2.1, 0, \"FLOOR\")        | -3",
            "ROUND(-2.9, 0, \"CEILING\")      | -2",
            "ROUND(1.23456, 2, \"HALF_UP\")   | 1.23",
            "ROUND(1234567, -3, \"HALF_UP\")  | 1235000",
            "ROUND(1234499, -3, \"HALF_UP\")  | 1234000",
            "ROUND(1234500, -3, \"HALF_EVEN\")| 1234000",
            "ROUND(1234567, -3, \"DOWN\")     | 1234000",
            "ROUND(384615.3846, 0, \"HALF_UP\")| 384615",
    })
    void roundModesAndNegativeDigits(String source, String expected) {
        assertNum(source, expected);
    }

    @Test
    void roundNeverHasANegativeScaleAndTheModeIsMandatoryAndLiteral() {
        BigDecimal r = YflTestSupport.num("ROUND(1234567, -3, \"HALF_UP\")");
        assertThat(r.scale()).isZero();
        assertThat(r.toPlainString()).isEqualTo("1235000");
        assertError("ROUND(1.5, 0)", "YFL-TYP-002");
        assertError("ROUND(1.5, 0, \"NEAREST\")", "YFL-TYP-007");
        assertError("ROUND(1.5, 0, IF(TRUE, \"UP\", \"DOWN\"))", "YFL-TYP-004");
        assertError("ROUND(1.5, 0.5, \"UP\")", "YFL-TYP-003");
        assertCalcError("ROUND(1.5, 21, \"UP\")", "ROUND_DIGITS");
        assertNum("ROUND(1.5, 1 - 1, \"UP\")", "2");        // digits may be computed
    }

    @Test
    void dates() {
        assertThat(eval("DATE(2027, 2, 28)")).isEqualTo(LocalDate.of(2027, 2, 28));
        assertCalcError("DATE(2027, 2, 29)", "INVALID_DATE");
        assertCalcError("DATE(2027, 13, 1)", "INVALID_DATE");
        assertNum("YEAR(DATE(2027, 3, 4))", "2027");
        assertNum("MONTH(DATE(2027, 3, 4))", "3");
        assertNum("DAY(DATE(2027, 3, 4))", "4");
        assertThat(eval("EOMONTH(DATE(2028, 1, 15), 1)")).isEqualTo(LocalDate.of(2028, 2, 29));  // leap year
        assertThat(eval("EOMONTH(DATE(2027, 1, 15), 1)")).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(eval("EOMONTH(DATE(2027, 3, 15), 0)")).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(eval("EOMONTH(DATE(2027, 3, 15), -1)")).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(eval("EDATE(DATE(2027, 1, 31), 1)")).isEqualTo(LocalDate.of(2027, 2, 28));   // clamped
        assertThat(eval("EDATE(DATE(2027, 1, 31), 12)")).isEqualTo(LocalDate.of(2028, 1, 31));
        assertNum("DAYS_BETWEEN(DATE(2027, 1, 26), DATE(2027, 2, 25))", "30");
        assertNum("DAYS_BETWEEN(DATE(2027, 2, 25), DATE(2027, 1, 26))", "-30");
        assertNum("MONTHS_BETWEEN(DATE(2020, 6, 15), DATE(2027, 6, 14))", "83");   // whole months only
        assertNum("MONTHS_BETWEEN(DATE(2020, 6, 15), DATE(2027, 6, 15))", "84");
        assertError("YEAR(2027)", "YFL-TYP-003");
        assertError("EDATE(DATE(2027,1,1), 1.5)", "YFL-TYP-003");
    }

    @Test
    void blankValuesAreErrorsUnlessCheckedWithIsBlank() {
        Map<String, Object> attrs = new HashMap<>();
        attrs.put("end_date", null);
        attrs.put("hire_date", LocalDate.of(2020, 6, 15));
        var ctx = new YflTestSupport.Ctx(Map.of(), attrs);
        assertThat(eval("ISBLANK(ATTR(\"end_date\"))", ctx)).isEqualTo(true);
        assertThat(eval("ISBLANK(ATTR(\"hire_date\"))", ctx)).isEqualTo(false);
        assertThat(eval("IF(ISBLANK(ATTR(\"end_date\")), DATE(2027,1,31), ATTR(\"end_date\"))", ctx))
                .isEqualTo(LocalDate.of(2027, 1, 31));
        assertCalcError("YEAR(ATTR(\"end_date\"))", ctx, "BLANK_VALUE");
        assertCalcError("ATTR(\"end_date\") < DATE(2027,1,1)", ctx, "BLANK_VALUE");
        // a blank chosen branch passes through; the host decides what a blank result means
        assertThat(eval("IF(TRUE, ATTR(\"end_date\"), DATE(2027,1,1))", ctx)).isNull();
    }

    @Test
    void everyStandardFunctionIsDocumentedInBothLanguages() {
        for (FunctionDef f : StandardFunctions.SET.functions()) {
            assertThat(f.doc()).as(f.name()).isNotNull();
            assertThat(f.doc().vi()).as(f.name()).isNotBlank();
            assertThat(f.doc().en()).as(f.name()).isNotBlank();
            assertThat(f.doc().signature()).as(f.name()).startsWith(f.name() + "(");
            assertThat(f.since()).isEqualTo("1.0");
        }
    }
}

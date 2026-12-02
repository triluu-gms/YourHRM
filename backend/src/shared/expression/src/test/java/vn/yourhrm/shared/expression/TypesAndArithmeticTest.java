package vn.yourhrm.shared.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.yourhrm.shared.expression.YflTestSupport.assertCalcError;
import static vn.yourhrm.shared.expression.YflTestSupport.assertError;
import static vn.yourhrm.shared.expression.YflTestSupport.assertNum;
import static vn.yourhrm.shared.expression.YflTestSupport.compile;
import static vn.yourhrm.shared.expression.YflTestSupport.error;
import static vn.yourhrm.shared.expression.YflTestSupport.num;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** US-PAY-002: types are checked before evaluation; decimal arithmetic is exact, deterministic and bounded. */
class TypesAndArithmeticTest {

    @Test
    void integerStaysIntegerExceptDivision() {
        assertThat(compile("1 + 2 * 3").type()).isEqualTo(YflType.INTEGER);
        assertThat(compile("1 + 2.0").type()).isEqualTo(YflType.DECIMAL);
        assertThat(compile("6 / 3").type()).isEqualTo(YflType.DECIMAL);
        assertThat(compile("-5").type()).isEqualTo(YflType.INTEGER);
    }

    @Test
    void decimalsAreExactNotBinary() {
        assertNum("0.1 + 0.2", "0.3");
        assertThat(num("0.1 + 0.2")).isEqualTo(new BigDecimal("0.3"));
        assertNum("1000000 * 0.105", "105000");
        assertNum("5000000 * 0.08 + 5000000 * 0.015 + 5000000 * 0.01", "525000");
    }

    @Test
    void divisionKeeps34SignificantDigitsWithBankersRounding() {
        BigDecimal third = num("1 / 3");
        assertThat(third.precision()).isEqualTo(34);
        assertThat(third.toPlainString()).startsWith("0.3333333333");
        // dividing is not rounding to VND: 10,000,000 / 26 keeps its decimals until ROUND or the component rule
        assertThat(num("10000000 / 26").scale()).isGreaterThan(20);
    }

    @Test
    void divisionByZeroIsACalculationErrorNeverZero() {
        assertCalcError("1 / 0", "DIV_ZERO");
        assertCalcError("1 / (2 - 2)", "DIV_ZERO");
        assertCalcError("1 / 0.000", "DIV_ZERO");
    }

    @Test
    void magnitudeIsBounded() {
        assertError("1000000000000000000000000", "YFL-LIM-004");     // 10^24 literal
        assertNum("999999999999999999999999", "999999999999999999999999");
        assertCalcError("999999999999999999999999 + 1", "OVERFLOW");
        assertCalcError("1000000000000 * 1000000000000", "OVERFLOW");
    }

    @Test
    void operatorsAreTyped() {
        assertError("1 + \"a\"", "YFL-TYP-001");
        assertError("\"a\" & 1", "YFL-TYP-001");
        assertError("TRUE + 1", "YFL-TYP-001");
        assertError("\"a\" < \"b\"", "YFL-TYP-001");     // no locale ordering of text
        assertError("TRUE > FALSE", "YFL-TYP-001");
        assertError("1 = \"1\"", "YFL-TYP-001");
        assertError("-\"a\"", "YFL-TYP-008");
        assertError("-TRUE", "YFL-TYP-008");
        assertThat(YflTestSupport.eval("TRUE = TRUE")).isEqualTo(true);
        assertThat(YflTestSupport.eval("\"a\" <> \"b\"")).isEqualTo(true);
        assertThat(YflTestSupport.eval("DATE(2027,1,1) < DATE(2027,1,2)")).isEqualTo(true);
        assertThat(YflTestSupport.eval("1 = 1.000")).isEqualTo(true);
    }

    @Test
    void theResultTypeMustMatchTheFormula() {
        CompileResult r = Yfl.compile("\"x\"", YflTestSupport.HOST, YflTestSupport.CATALOG, YflType.DECIMAL);
        assertThat(r.ok()).isFalse();
        assertThat(r.errors().get(0).code()).isEqualTo("YFL-TYP-005");
        assertThat(r.errors().get(0).messageEn()).contains("decimal number").contains("text");
        assertThat(r.errors().get(0).messageVi()).contains("số thập phân").contains("văn bản");
        assertThat(Yfl.compile("1", YflTestSupport.HOST, null, YflType.DECIMAL).ok()).isTrue();    // INTEGER widens
        assertThat(Yfl.compile("1.5", YflTestSupport.HOST, null, YflType.INTEGER).ok()).isFalse();
        assertThat(Yfl.compile("1 > 0", YflTestSupport.HOST, null, YflType.BOOLEAN).ok()).isTrue();
    }

    @Test
    void independentErrorsAreAllReportedButAFailedNodeIsNotReportedTwice() {
        CompileResult r = compile("UNKNOWN_FN(1) + MAX(\"a\") + (1 + \"b\")");
        assertThat(r.errors()).extracting(Diagnostic::code)
                .containsExactly("YFL-REF-001", "YFL-TYP-003", "YFL-TYP-001");
    }

    @Test
    void evaluationIsDeterministic() {
        CompiledFormula f = compile("ROUND(10000000 / 26 * 23, 0, \"HALF_UP\") + MAX(1.5, 2)").orThrow();
        Object first = f.evaluate(new YflTestSupport.Ctx(java.util.Map.of(), java.util.Map.of()));
        for (int i = 0; i < 100; i++) {
            assertThat(f.evaluate(new YflTestSupport.Ctx(java.util.Map.of(), java.util.Map.of()))).isEqualTo(first);
        }
        assertThat((BigDecimal) first).isEqualByComparingTo("8846156");
    }

    @Test
    void errorPositionCoversTheOffendingNode() {
        Diagnostic d = error("1 + MAX(\"a\")");
        assertThat(d.span().column()).isEqualTo(9);
        assertThat(d.span().length()).isEqualTo(3);
    }
}

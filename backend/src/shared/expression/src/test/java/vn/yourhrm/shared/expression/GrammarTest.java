package vn.yourhrm.shared.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.yourhrm.shared.expression.YflTestSupport.assertError;
import static vn.yourhrm.shared.expression.YflTestSupport.assertNum;
import static vn.yourhrm.shared.expression.YflTestSupport.error;
import static vn.yourhrm.shared.expression.YflTestSupport.eval;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** US-PAY-001: every grammar rule, precedence as in Excel, and coded, positioned syntax errors. */
class GrammarTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1 + 2 * 3            | 7",
            "(1 + 2) * 3          | 9",
            "10 - 4 - 3           | 3",       // left-associative
            "100 / 10 / 2         | 5",
            "-2 * 3               | -6",
            "-(2 + 3)             | -5",
            "2 * -3               | -6",
            "- - 4                | 4",
            "1.5 + 0.25           | 1.75",
            "0.105 * 1000000      | 105000",
    })
    void arithmeticAndPrecedence(String source, String expected) {
        assertNum(source, expected);
    }

    @Test
    void comparisonsBindLooserThanArithmeticAndConcat() {
        assertThat(eval("1 + 1 = 2")).isEqualTo(true);
        assertThat(eval("\"a\" & \"b\" = \"ab\"")).isEqualTo(true);
        assertThat(eval("2 * 3 > 5")).isEqualTo(true);
        assertThat(eval("3 <> 3")).isEqualTo(false);
        assertThat(eval("2 <= 2")).isEqualTo(true);
        assertThat(eval("2 >= 3")).isEqualTo(false);
        assertThat(eval("1 < 2")).isEqualTo(true);
    }

    @Test
    void whitespaceAndLineBreaksAreIgnored() {
        assertNum("  7  \t\n + 1", "8");
        assertNum("MAX(\n  1,\r\n  2\n)", "2");
    }

    @Test
    void literals() {
        assertThat(eval("TRUE")).isEqualTo(true);
        assertThat(eval("false")).isEqualTo(false);
        assertThat(eval("\"Lương \"\"cơ bản\"\"\"")).isEqualTo("Lương \"cơ bản\"");
        assertThat(eval("\"\"")).isEqualTo("");
        assertThat(YflTestSupport.compile("7").type()).isEqualTo(YflType.INTEGER);
        assertThat(YflTestSupport.compile("7.0").type()).isEqualTo(YflType.DECIMAL);
    }

    @Test
    void functionNamesAndBareReferencesAreCaseInsensitive() {
        var ctx = YflTestSupport.Ctx.of(java.util.Map.of("BASIC", new java.math.BigDecimal("10")));
        assertThat(eval("max(basic, 3)", ctx)).isEqualTo(new java.math.BigDecimal("10"));
        assertThat(eval("If(True, 1, 2)")).isEqualTo(new java.math.BigDecimal("1"));
    }

    @Test
    void callsWithZeroOneAndManyArguments() {
        assertNum("MAX(1)", "1");
        assertNum("MAX(1, 5, 3)", "5");
        assertError("MAX()", "YFL-TYP-002");
    }

    @Test
    void syntaxErrorsAreCodedAndPositioned() {
        Diagnostic d = error("1 + * 2");
        assertThat(d.code()).isEqualTo("YFL-SYN-001");
        assertThat(d.span().line()).isEqualTo(1);
        assertThat(d.span().column()).isEqualTo(5);
        assertThat(d.messageVi()).contains("*");
        assertThat(d.messageEn()).contains("*");
        assertThat(d.category()).isEqualTo("SYNTAX");

        Diagnostic second = error("1 +\n  2 2");
        assertThat(second.span().line()).isEqualTo(2);
        assertThat(second.span().column()).isEqualTo(5);
    }

    @Test
    void specificSyntaxErrors() {
        assertError("", "YFL-SYN-006");
        assertError("   ", "YFL-SYN-006");
        assertError("1 +", "YFL-SYN-002");
        assertError("MAX(1, 2", "YFL-SYN-005");
        assertError("(1 + 2", "YFL-SYN-005");
        assertError("1 + 2)", "YFL-SYN-001");
        assertError("1 # 2", "YFL-SYN-003");
        assertError("\"open", "YFL-SYN-007");
        assertError("1 2", "YFL-SYN-001");
        assertError("MAX(1,)", "YFL-SYN-001");
    }

    @Test
    void semicolonsAndDecimalCommasAreRefusedWithAHelpfulMessage() {
        Diagnostic d = error("ROUND(1; 0; \"HALF_UP\")");
        assertThat(d.code()).isEqualTo("YFL-SYN-004");
        assertThat(d.messageEn()).contains("\",\"").contains("\".\"");
        assertThat(d.messageVi()).contains("\",\"");
        // a decimal comma outside a call is two values side by side
        assertError("0,105", "YFL-SYN-001");
    }

    @Test
    void noExponentsNoThousandSeparatorsNoAssignment() {
        assertError("1e5", "YFL-SYN-001");          // 1 followed by the name E5
        assertError("1,000,000", "YFL-SYN-001");
        assertError("x := 1", "YFL-SYN-003");
    }
}

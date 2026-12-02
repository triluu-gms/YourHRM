package vn.yourhrm.shared.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.yourhrm.shared.expression.YflTestSupport.assertCalcError;
import static vn.yourhrm.shared.expression.YflTestSupport.assertError;
import static vn.yourhrm.shared.expression.YflTestSupport.compile;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * US-PAY-006 escape suite: hostile formulas fail at compile time with a clear code or hit a limit, without side
 * effects, stack overflows or hangs.
 */
class SandboxTest {

    @Test
    void sourceLengthIsLimited() {
        assertError("1+".repeat(5_000) + "1", "YFL-LIM-001");
    }

    @Test
    void parenthesisNestingIsRefusedBeforeTheParserRecurses() {
        String deep = "(".repeat(100_000) + "1" + ")".repeat(100_000);
        CompileResult r = Yfl.compile(deep, YflTestSupport.HOST, null, null, Yfl.LANGUAGE_VERSION,
                new Limits(1_000_000, 2_000, 64, 100_000, 1_000, BigDecimal.TEN.pow(24)));
        assertThat(r.errors()).extracting(Diagnostic::code).containsExactly("YFL-LIM-003");
        assertError("(".repeat(65) + "1" + ")".repeat(65), "YFL-LIM-003");
        assertThat(compile("(".repeat(60) + "1" + ")".repeat(60)).ok()).isTrue();
    }

    @Test
    void unaryMinusChainsAndNestedCallsAreLimited() {
        assertError("-".repeat(200) + "1", "YFL-LIM-003");
        assertError("ABS(".repeat(70) + "1" + ")".repeat(70), "YFL-LIM-003");
    }

    @Test
    void nodeCountIsLimited() {
        // 3,001 literals, well under the source limit: refused for size, not length
        assertError("1" + "+1".repeat(3_000), "YFL-LIM-002");
        assertThat(compile("1" + "+1".repeat(900)).ok()).isTrue();   // 1,801 nodes, a flat sum is not deep
    }

    @Test
    void stepsAreLimitedPerEvaluation() {
        Limits tight = new Limits(8 * 1024, 2_000, 64, 50, 1_000, BigDecimal.TEN.pow(24));
        CompiledFormula f = Yfl.compile("1" + "+1".repeat(100), YflTestSupport.HOST, null, null,
                Yfl.LANGUAGE_VERSION, tight).orThrow();
        try {
            f.evaluate(null);
            throw new AssertionError("expected STEP_LIMIT");
        } catch (EvaluationException e) {
            assertThat(e.code()).isEqualTo("STEP_LIMIT");
        }
        // a fresh evaluation starts from zero steps
        CompiledFormula small = Yfl.compile("1+1", YflTestSupport.HOST, null, null, Yfl.LANGUAGE_VERSION, tight)
                .orThrow();
        for (int i = 0; i < 100; i++) {
            assertThat(small.evaluate(null)).isEqualTo(BigDecimal.valueOf(2));
        }
    }

    @Test
    void textIsLimited() {
        assertError("\"" + "x".repeat(1_001) + "\"", "YFL-LIM-005");
        String half = "\"" + "x".repeat(600) + "\"";
        assertCalcError(half + " & " + half + " = \"\"", "TEXT_TOO_LONG");
    }

    @Test
    void exponentBlowUpIsBounded() {
        // repeated squaring would explode without the magnitude limit
        String square = "1000";
        for (int i = 0; i < 5; i++) {
            square = "(" + square + ") * (" + square + ")";
        }
        assertCalcError(square, "OVERFLOW");
        assertCalcError("1 / 0.000000000000000000000000001", "OVERFLOW");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "T(java.lang.Runtime).getRuntime().exec(\"calc\")",
            "${7*7}",
            "#{7*7}",
            "java.lang.System.exit(0)",
            "new java.io.File(\"/\")",
            "getClass()",
            "Class.forName(\"x\")",
            "EVAL(\"1+1\")",
            "INDIRECT(\"A1\")",
            "x = 1; y = 2",
            "LAMBDA(x, x)(1)",
            "BASIC.toString()",
            "\"a\" + `cmd`",
            "IMPORT(\"x\")",
            "WHILE(TRUE, 1)",
            "1 /* comment */ + 1",
            "BASIC[0]",
            "@BASIC",
            "BASİC",             // dotted capital I
            "ＢＡＳＩＣ",               // full-width letters
            "BASIC​",            // zero-width space
    })
    void hostileFormulasAreRefusedAtCompileTime(String source) {
        CompileResult r = compile(source);
        assertThat(r.ok()).as(source).isFalse();
        assertThat(r.errors().get(0).code()).as(source).matches("YFL-(SYN|REF|TYP|LIM)-\\d{3}");
        assertThat(r.errors().get(0).messageVi()).isNotBlank();
        assertThat(r.errors().get(0).messageEn()).isNotBlank();
    }

    @Test
    void evaluationSeesOnlyWhatTheHostHandsIn() {
        // the only way to data is a host function reading the context; an unknown element is not an escape hatch
        var ctx = YflTestSupport.Ctx.of(Map.of("BASIC", BigDecimal.TEN));
        assertThat(compile("BASIC * 2").orThrow().evaluate(ctx)).isEqualTo(new BigDecimal("20"));
        assertError("SECRET", "YFL-REF-002");
    }
}

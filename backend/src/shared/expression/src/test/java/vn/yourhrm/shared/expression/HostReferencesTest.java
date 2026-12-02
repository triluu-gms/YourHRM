package vn.yourhrm.shared.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static vn.yourhrm.shared.expression.YflTestSupport.assertError;
import static vn.yourhrm.shared.expression.YflTestSupport.compile;
import static vn.yourhrm.shared.expression.YflTestSupport.error;
import static vn.yourhrm.shared.expression.YflTestSupport.eval;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The host SPI: dependencies, catalog checks at compile time (US-PAY-003/005), bare references, versions, context. */
class HostReferencesTest {

    @Test
    void dependenciesAreExtractedSortedAndDistinct() {
        CompileResult r = compile("BASIC + ELEMENT(\"ALLOW_MEAL\") + basic + IF(ATTR(\"member\"), GROSS, 0)");
        assertThat(r.ok()).isTrue();
        assertThat(r.dependencies()).extracting(Dependency::toString)
                .containsExactly("ATTR:member", "ELEMENT:ALLOW_MEAL", "ELEMENT:BASIC", "ELEMENT:GROSS");
        assertThat(r.formula().dependencies()).isEqualTo(r.dependencies());
    }

    @Test
    void unknownReferencesAreRefusedAtCompileTimeInBothLanguages() {
        Diagnostic d = error("BASIC + BONUS_X");
        assertThat(d.code()).isEqualTo("YFL-REF-002");
        assertThat(d.messageEn()).isEqualTo("Unknown pay component \"BONUS_X\"");
        assertThat(d.messageVi()).isEqualTo("Không tìm thấy thành phần lương \"BONUS_X\"");
        assertThat(d.span().column()).isEqualTo(9);
        assertError("ATTR(\"salary_secret\")", "YFL-REF-002");
        // the dependency is still listed, so the editor can show it
        assertThat(compile("BASIC + BONUS_X").dependencies()).extracting(Dependency::code)
                .containsExactly("BASIC", "BONUS_X");
    }

    @Test
    void dependencyArgumentsMustBeLiteralsSoDependenciesAreStatic() {
        assertError("ELEMENT(\"BA\" & \"SIC\")", "YFL-TYP-004");
        assertError("ATTR(IF(TRUE, \"category\", \"grade\"))", "YFL-TYP-004");
    }

    @Test
    void theCatalogTypesHostReferences() {
        assertThat(compile("ATTR(\"hire_date\")").type()).isEqualTo(YflType.DATE);
        assertThat(compile("ATTR(\"grade\") + 1").type()).isEqualTo(YflType.INTEGER);
        assertError("ATTR(\"category\") + 1", "YFL-TYP-001");
        var ctx = new YflTestSupport.Ctx(Map.of("BASIC", new BigDecimal("10000000")),
                Map.of("hire_date", LocalDate.of(2020, 6, 15), "category", "FACTORY"));
        assertThat(eval("IF(ATTR(\"category\") = \"FACTORY\", BASIC * 0.1, 0)", ctx))
                .isEqualTo(new BigDecimal("1000000.0"));
        assertThat(eval("MONTHS_BETWEEN(ATTR(\"hire_date\"), DATE(2027,6,15))", ctx))
                .isEqualTo(BigDecimal.valueOf(84));
    }

    @Test
    void bareIdentifiersNeedAHostThatAllowsThem() {
        CompileResult r = Yfl.compile("BASIC", StandardFunctions.SET, YflTestSupport.CATALOG, null);
        assertThat(r.errors()).extracting(Diagnostic::code).containsExactly("YFL-REF-003");
        assertThatThrownBy(() -> FunctionSet.builder().addAll(StandardFunctions.SET).bareReference("MAX").build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unknownFunctionsAndFunctionsFromALaterVersionAreRefused() {
        assertError("TODAY()", "YFL-REF-001");
        assertError("EVAL(\"1\")", "YFL-REF-001");
        FunctionDef future = FunctionDef.builder("HAS_ATT").args(0).since("1.1")
                .signature(s -> YflType.BOOLEAN).strict((f, a) -> true).build();
        FunctionSet set = FunctionSet.builder().addAll(StandardFunctions.SET).add(future).build();
        CompileResult old = Yfl.compile("HAS_ATT()", set, null, null, "1.0", Limits.DEFAULT);
        assertThat(old.errors()).extracting(Diagnostic::code).containsExactly("YFL-REF-004");
        assertThat(Yfl.compile("HAS_ATT()", set, null, null, "1.1", Limits.DEFAULT).ok()).isTrue();
    }

    @Test
    void hostErrorsCarryTheirCodeAndThePlaceOfTheFailingCall() {
        FunctionDef lookup = FunctionDef.builder("LOOKUP").args(2)
                .dependency(0, "TABLE", "bảng", "table")
                .signature(s -> YflType.DECIMAL)
                .strict((f, a) -> {
                    throw EvaluationException.of("LOOKUP_KEY_MISSING", "Không có khóa", "Key missing",
                            (String) a[1]);
                })
                .build();
        FunctionSet set = FunctionSet.builder().addAll(StandardFunctions.SET).add(lookup).build();
        CompiledFormula f = Yfl.compile("1 + LOOKUP(\"RATES\", \"K9\")", set, (k, c) -> java.util.Optional.of(
                YflType.TABLE), null).orThrow();
        assertThatThrownBy(() -> f.evaluate(null)).isInstanceOfSatisfying(EvaluationException.class, e -> {
            assertThat(e.code()).isEqualTo("LOOKUP_KEY_MISSING");
            assertThat(e.args()).containsExactly("K9");
            assertThat(e.span().column()).isEqualTo(5);
        });
    }

    @Test
    void aCompiledFormulaIsSharedSafelyBetweenThreads() throws Exception {
        CompiledFormula f = compile("ROUND(BASIC / 26 * 22, 0, \"HALF_UP\")").orThrow();
        List<Thread> threads = new java.util.ArrayList<>();
        List<Throwable> failures = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        for (int t = 0; t < 8; t++) {
            long base = 1_000_000L * (t + 1);
            threads.add(Thread.ofPlatform().start(() -> {
                try {
                    for (int i = 0; i < 2_000; i++) {
                        var ctx = YflTestSupport.Ctx.of(Map.of("BASIC", BigDecimal.valueOf(base)));
                        BigDecimal expected = BigDecimal.valueOf(base).divide(BigDecimal.valueOf(26), Frame.MC)
                                .multiply(BigDecimal.valueOf(22), Frame.MC)
                                .setScale(0, java.math.RoundingMode.HALF_UP);
                        assertThat((BigDecimal) f.evaluate(ctx)).isEqualByComparingTo(expected);
                    }
                } catch (Throwable e) {
                    failures.add(e);
                }
            }));
        }
        for (Thread t : threads) {
            t.join();
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void theContextTypeIsChecked() {
        CompiledFormula f = compile("BASIC").orThrow();
        assertThatThrownBy(() -> f.evaluate("not a context")).isInstanceOf(IllegalStateException.class);
    }
}

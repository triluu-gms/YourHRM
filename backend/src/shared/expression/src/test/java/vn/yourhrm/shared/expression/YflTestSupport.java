package vn.yourhrm.shared.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Helpers: a tiny test host with ELEMENT / ATTR references, and compile/evaluate shortcuts. */
final class YflTestSupport {

    /** The test host context: element values and attribute values by code (null value = BLANK). */
    record Ctx(Map<String, BigDecimal> elements, Map<String, Object> attributes) {
        static Ctx of(Map<String, BigDecimal> elements) {
            return new Ctx(elements, Map.of());
        }
    }

    static final FunctionDef ELEMENT = FunctionDef.builder("ELEMENT").args(1)
            .dependency(0, "ELEMENT", "thành phần lương", "pay component")
            .signature(s -> YflType.DECIMAL)
            .strict((f, a) -> {
                BigDecimal v = f.context(Ctx.class).elements().get((String) a[0]);
                return v == null ? BigDecimal.ZERO : v;
            })
            .build();

    static final FunctionDef ATTR = FunctionDef.builder("ATTR").args(1)
            .dependency(0, "ATTR", "thuộc tính", "attribute")
            .signature(s -> s.referenceType(0))
            .strict((f, a) -> f.context(Ctx.class).attributes().get((String) a[0]))
            .build();

    static final FunctionSet HOST = FunctionSet.builder().addAll(StandardFunctions.SET).add(ELEMENT).add(ATTR)
            .bareReference("ELEMENT").build();

    static final Map<String, YflType> ATTRS = Map.of("hire_date", YflType.DATE, "category", YflType.TEXT,
            "end_date", YflType.DATE, "member", YflType.BOOLEAN, "grade", YflType.INTEGER);

    static final ReferenceCatalog CATALOG = (kind, code) -> switch (kind) {
        case "ELEMENT" -> List.of("BASIC", "ALLOW_MEAL", "GROSS", "OT_PAY").contains(code)
                ? Optional.of(YflType.DECIMAL) : Optional.empty();
        case "ATTR" -> Optional.ofNullable(ATTRS.get(code));
        default -> Optional.empty();
    };

    private YflTestSupport() {
    }

    static CompileResult compile(String source) {
        return Yfl.compile(source, HOST, CATALOG, null);
    }

    static Object eval(String source) {
        return eval(source, new Ctx(Map.of(), Map.of()));
    }

    static Object eval(String source, Ctx ctx) {
        CompileResult r = compile(source);
        assertThat(r.errors()).as("errors of %s", source).isEmpty();
        return r.formula().evaluate(ctx);
    }

    static BigDecimal num(String source) {
        return (BigDecimal) eval(source);
    }

    static void assertNum(String source, String expected) {
        assertThat(num(source)).as(source).isEqualByComparingTo(expected);
    }

    /** The single diagnostic code of a failing compile. */
    static Diagnostic error(String source) {
        CompileResult r = compile(source);
        assertThat(r.ok()).as("%s should not compile", source).isFalse();
        return r.errors().get(0);
    }

    static void assertError(String source, String code) {
        assertThat(error(source).code()).as(source).isEqualTo(code);
    }

    static void assertCalcError(String source, String code) {
        assertCalcError(source, new Ctx(Map.of(), Map.of()), code);
    }

    static void assertCalcError(String source, Ctx ctx, String code) {
        CompiledFormula f = compile(source).orThrow();
        assertThatThrownBy(() -> f.evaluate(ctx)).as(source).isInstanceOfSatisfying(EvaluationException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }
}

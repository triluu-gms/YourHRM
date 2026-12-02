package vn.yourhrm.payroll.internal.domain.formula;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;
import vn.yourhrm.shared.expression.CompileResult;
import vn.yourhrm.shared.expression.Diagnostic;
import vn.yourhrm.shared.expression.EvaluationException;
import vn.yourhrm.shared.expression.Yfl;
import vn.yourhrm.shared.expression.YflType;

/**
 * Runs every golden scenario in {@code src/test/resources/yfl-golden/*.yaml} (BR-PAY-005 golden tests; the SP-4
 * harness of US-PAY-008: the BA adds the pilot's rules here without writing Java). See {@code README.md} in that
 * folder for the format. Numbers and dates are read as text and parsed exactly, never through floating point.
 */
class YflGoldenTest {

    @TestFactory
    Stream<DynamicNode> golden() throws IOException, URISyntaxException {
        Path dir = Path.of(YflGoldenTest.class.getResource("/yfl-golden").toURI());
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.toString().endsWith(".yaml")).sorted().toList();
        }
        assertThat(files).as("golden scenarios").isNotEmpty();
        return files.stream().map(YflGoldenTest::scenario);
    }

    @SuppressWarnings("unchecked")
    private static DynamicNode scenario(Path file) {
        Map<String, Object> doc;
        try (InputStream in = Files.newInputStream(file)) {
            doc = yaml().load(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        String name = file.getFileName() + ": " + doc.getOrDefault("name", "");
        Map<String, Object> base = (Map<String, Object>) doc.getOrDefault("context", Map.of());
        List<Map<String, Object>> cases = (List<Map<String, Object>>) doc.get("cases");
        assertThat(cases).as(name + " cases").isNotEmpty();
        List<DynamicTest> tests = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            Map<String, Object> c = cases.get(i);
            String formula = String.valueOf(c.get("formula")).strip();
            String label = "[" + (i + 1) + "] " + c.getOrDefault("name", formula);
            tests.add(DynamicTest.dynamicTest(label, file.toUri(), () -> run(base, c, formula)));
        }
        return DynamicContainer.dynamicContainer(name, file.toUri(), tests.stream());
    }

    @SuppressWarnings("unchecked")
    private static void run(Map<String, Object> base, Map<String, Object> c, String formula) {
        Map<String, Object> merged = merge(base, (Map<String, Object>) c.getOrDefault("context", Map.of()));
        MapFormulaContext ctx = context(merged);
        YflType type = c.containsKey("type") ? YflType.valueOf(String.valueOf(c.get("type"))) : null;
        CompileResult r = Yfl.compile(formula, PayrollFunctions.SET, ctx.catalog(), type);
        if (c.containsKey("expectCompileError")) {
            assertThat(r.errors()).as(formula).extracting(Diagnostic::code).contains(str(c.get("expectCompileError")));
            return;
        }
        assertThat(r.errors()).as("compile errors of %s", formula).isEmpty();
        if (c.containsKey("dependencies")) {
            assertThat(r.dependencies()).extracting(Object::toString).as(formula)
                    .containsExactlyElementsOf((List<String>) c.get("dependencies"));
        }
        if (c.containsKey("expectError")) {
            assertThatThrownBy(() -> r.formula().evaluate(ctx)).as(formula)
                    .isInstanceOfSatisfying(EvaluationException.class,
                            e -> assertThat(e.code()).isEqualTo(str(c.get("expectError"))));
            return;
        }
        Object actual = r.formula().evaluate(ctx);
        Object expected = c.get("expect");
        switch (r.type()) {
            case DECIMAL, INTEGER -> assertThat((BigDecimal) actual).as(formula)
                    .isEqualByComparingTo(new BigDecimal(str(expected)));
            case DATE -> assertThat(actual).as(formula).isEqualTo(LocalDate.parse(str(expected)));
            case BOOLEAN -> assertThat(actual).as(formula).isEqualTo(expected);
            default -> assertThat(actual).as(formula).isEqualTo(expected == null ? null : str(expected));
        }
    }

    @SuppressWarnings("unchecked")
    private static MapFormulaContext context(Map<String, Object> m) {
        MapFormulaContext ctx = new MapFormulaContext();
        map(m, "elements").forEach((k, v) -> ctx.element(k, str(v)));
        list(m, "components").forEach(ctx::component);
        map(m, "params").forEach(ctx::param);
        map(m, "paramTypes").forEach((k, v) -> ctx.paramTypes.put(k, YflType.valueOf(str(v))));
        map(m, "attendance").forEach((k, v) -> ctx.att(k, str(v)));
        list(m, "attendanceCategories").forEach(ctx::attCategory);
        map(m, "inputs").forEach((k, v) -> ctx.input(k, str(v)));
        map(m, "ytd").forEach((k, v) -> ctx.ytd(k, str(v)));
        map(m, "employee").forEach((k, v) -> {
            EmployeeAttribute a = EmployeeAttribute.byCode(k)
                    .orElseThrow(() -> new IllegalArgumentException("unknown employee attribute " + k));
            ctx.emp(a, v == null ? null : switch (a.type()) {
                case DATE -> LocalDate.parse(str(v));
                case DECIMAL, INTEGER -> new BigDecimal(str(v));
                case BOOLEAN -> v;
                default -> str(v);
            });
        });
        map(m, "tables").forEach((code, t) -> {
            Map<String, Object> table = (Map<String, Object>) t;
            List<YflType> keyTypes = ((List<Object>) table.get("keyTypes")).stream()
                    .map(x -> YflType.valueOf(str(x))).toList();
            YflType valueType = YflType.valueOf(str(table.getOrDefault("valueType", "DECIMAL")));
            Map<String, Object> rows = new LinkedHashMap<>();
            for (Map<String, Object> row : (List<Map<String, Object>>) table.get("rows")) {
                List<String> keys = ((List<Object>) row.get("keys")).stream()
                        .map(k -> LookupKeys.canonical(numeric(k) ? new BigDecimal(str(k)) : str(k))).toList();
                Object value = row.get("value");
                rows.put(String.join("|", keys), valueType.numeric() ? new BigDecimal(str(value)) : value);
            }
            ctx.table(code, keyTypes, valueType, rows);
        });
        map(m, "bands").forEach((code, b) -> ctx.bands(code, ((List<Map<String, Object>>) b).stream()
                .map(x -> new Band(new BigDecimal(str(x.get("from")))
                        , x.get("to") == null ? null : new BigDecimal(str(x.get("to"))),
                        new BigDecimal(str(x.get("rate"))),
                        x.get("fixed") == null ? null : new BigDecimal(str(x.get("fixed")))))
                .toList()));
        Map<String, Object> period = map(m, "period");
        if (period.containsKey("start")) {
            ctx.periodStart = LocalDate.parse(str(period.get("start")));
        }
        if (period.containsKey("end")) {
            ctx.periodEnd = LocalDate.parse(str(period.get("end")));
        }
        if (period.containsKey("segmentStart")) {
            ctx.segmentStart = LocalDate.parse(str(period.get("segmentStart")));
        }
        if (period.containsKey("segmentEnd")) {
            ctx.segmentEnd = LocalDate.parse(str(period.get("segmentEnd")));
        }
        if (period.containsKey("stdDays")) {
            ctx.stdDays = new BigDecimal(str(period.get("stdDays")));
        }
        if (period.containsKey("stdHours")) {
            ctx.stdHours = new BigDecimal(str(period.get("stdHours")));
        }
        if (m.containsKey("prorationFactor")) {
            ctx.prorationFactor = new BigDecimal(str(m.get("prorationFactor")));
        }
        return ctx;
    }

    /** Section-wise merge: a case's section replaces keys of the scenario's section. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> merge(Map<String, Object> base, Map<String, Object> over) {
        Map<String, Object> out = new LinkedHashMap<>(base);
        over.forEach((k, v) -> {
            if (v instanceof Map<?, ?> vm && base.get(k) instanceof Map<?, ?> bm) {
                Map<String, Object> section = new LinkedHashMap<>((Map<String, Object>) bm);
                section.putAll((Map<String, Object>) vm);
                out.put(k, section);
            } else {
                out.put(k, v);
            }
        });
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? Map.of() : (Map<String, Object>) v;
    }

    @SuppressWarnings("unchecked")
    private static List<String> list(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? List.of() : ((List<Object>) v).stream().map(YflGoldenTest::str).toList();
    }

    private static boolean numeric(Object v) {
        return str(v).matches("-?\\d+(\\.\\d+)?");
    }

    private static String str(Object v) {
        return String.valueOf(v);
    }

    /** YAML with only booleans and null resolved: numbers and dates stay text, parsed exactly by the harness. */
    private static Yaml yaml() {
        LoaderOptions options = new LoaderOptions();
        Resolver resolver = new Resolver() {
            @Override
            protected void addImplicitResolvers() {
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.BOOL,
                        java.util.regex.Pattern.compile("^(?:true|True|TRUE|false|False|FALSE)$"), "tTfF");
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.NULL, NULL, "~nN\0");
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.NULL, EMPTY, null);
            }
        };
        return new Yaml(new SafeConstructor(options), new Representer(new org.yaml.snakeyaml.DumperOptions()),
                new org.yaml.snakeyaml.DumperOptions(), options, resolver);
    }
}

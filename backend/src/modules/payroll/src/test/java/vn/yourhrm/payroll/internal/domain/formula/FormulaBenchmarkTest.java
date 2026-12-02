package vn.yourhrm.payroll.internal.domain.formula;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.expression.CompiledFormula;
import vn.yourhrm.shared.expression.Dependency;
import vn.yourhrm.shared.expression.Yfl;
import vn.yourhrm.shared.expression.YflType;

/**
 * US-PAY-006 benchmark (NFR-PAY-005 budget: under 50 µs per element evaluation): a realistic 60-component structure
 * (rates, IF, CASE, LOOKUP, BRACKET, PRORATE, ROUND) evaluated in dependency order for many employees, each with its
 * own context. A plain timed loop with warm-up, not JMH: it guards against regressions by an order of magnitude, and
 * prints the measured figure for the PR description.
 */
class FormulaBenchmarkTest {

    static final int COMPONENTS = 60;

    static final Set<String> CODES = Set.copyOf(structure().keySet());

    @Test
    void sixtyComponentsEvaluateWellUnderFiftyMicrosecondsEach() {
        MapFormulaContext catalogSource = context(new BigDecimal("12000000"));
        Map<String, String> formulas = structure();
        Map<String, CompiledFormula> compiled = new HashMap<>();
        ComponentGraph graph = new ComponentGraph();
        formulas.forEach((code, text) -> {
            CompiledFormula f = Yfl.compile(text, PayrollFunctions.SET, catalogSource.catalog(), YflType.DECIMAL)
                    .orThrow();
            compiled.put(code, f);
            graph.addNode(code);
            f.dependencies().stream().filter(d -> d.kind().equals("ELEMENT")).map(Dependency::code)
                    .forEach(d -> graph.addEdge(code, d));
        });
        assertThat(graph.findCycle()).isEmpty();
        List<String> order = graph.order(new LinkedHashSet<>(formulas.keySet()), Map.of());

        run(order, compiled, 3_000);                       // warm-up (JIT)
        int employees = 5_000;
        long start = System.nanoTime();
        BigDecimal checksum = run(order, compiled, employees);
        long elapsed = System.nanoTime() - start;
        long evaluations = (long) employees * order.size();
        long nanosPerEvaluation = elapsed / evaluations;
        System.out.printf("YFL benchmark: %d components x %d employees = %d evaluations in %d ms, %.2f us each%n",
                order.size(), employees, evaluations, elapsed / 1_000_000, nanosPerEvaluation / 1000.0);
        assertThat(checksum.signum()).isPositive();
        assertThat(nanosPerEvaluation).as("ns per element evaluation").isLessThan(50_000);
    }

    private static BigDecimal run(List<String> order, Map<String, CompiledFormula> compiled, int employees) {
        BigDecimal checksum = BigDecimal.ZERO;
        for (int e = 0; e < employees; e++) {
            MapFormulaContext ctx = context(BigDecimal.valueOf(8_000_000L + e * 1_000L));
            for (String code : order) {
                BigDecimal v = (BigDecimal) compiled.get(code).evaluate(ctx);
                ctx.elements.put(code, v);
            }
            checksum = checksum.add(ctx.elements.get("NET_PAY"));
        }
        return checksum;
    }

    /** BASIC is an input; the rest are formulas building up to NET_PAY. */
    static Map<String, String> structure() {
        Map<String, String> f = new java.util.LinkedHashMap<>();
        f.put("DAILY_RATE", "BASIC / STD_DAYS()");
        f.put("HOURLY_RATE", "DAILY_RATE / 8");
        f.put("WORKED_PAY", "ROUND(DAILY_RATE * ATT(\"WORKED_DAYS\"), 0, \"HALF_UP\")");
        f.put("OT_WD", "ROUND(HOURLY_RATE * ATT(\"OT_HOURS.OT-WD\") * 1.5, 0, \"HALF_UP\")");
        f.put("OT_RD", "ROUND(HOURLY_RATE * ATT(\"OT_HOURS.OT-RD\") * 2, 0, \"HALF_UP\")");
        f.put("NIGHT", "ROUND(HOURLY_RATE * ATT(\"NIGHT_HOURS\") * 0.3, 0, \"HALF_UP\")");
        f.put("SCALE_PAY", "PRORATE(LOOKUP(\"SCALE\", EMP(\"grade_code\"), EMP(\"step_code\")))");
        f.put("SHIFT_ALLOW", "LOOKUP(\"SHIFT_RATE\", \"NIGHT\") * ATT(\"SHIFT_COUNT.NIGHT\")");
        f.put("HAZARD", "CASE(EMP(\"employee_category\"), \"FACTORY\", 300000, \"OFFICE\", 0, 100000)");
        f.put("SENIORITY", "IF(MONTHS_BETWEEN(EMP(\"hire_date\"), PERIOD_END()) >= 60, 500000, 0)");
        f.put("MEAL", "MIN(ATT(\"MEAL_ELIGIBLE_DAYS\") * 35000, PARAM(\"pit.meal_cap\"))");
        f.put("ATT_BONUS", "IF(AND(ATT(\"LATE_COUNT\") = 0, ATT(\"UNPAID_DAYS\") = 0), 500000, 0)");
        f.put("COMMISSION", "BRACKET(INPUT(\"SALES\"), \"COMMISSION\", \"FLAT\")");
        List<String> allowances = new ArrayList<>();
        for (int i = 1; i <= 34; i++) {
            String code = "ALLOW_" + i;
            f.put(code, "ROUND(IF(WORKED_PAY > " + (i * 100_000) + ", BASIC * 0.00" + (i % 9 + 1)
                    + ", 0) + MAX(0, " + (i * 1_000) + " - ATT(\"LATE_MIN\")), -3, \"HALF_UP\")");
            allowances.add(code);
        }
        f.put("GROSS", "WORKED_PAY + OT_WD + OT_RD + NIGHT + SCALE_PAY + SHIFT_ALLOW + HAZARD + SENIORITY + MEAL"
                + " + ATT_BONUS + COMMISSION + " + String.join(" + ", allowances));
        f.put("SI_BASE", "MIN(BASIC + HAZARD, PARAM(\"si.cap\"))");
        f.put("SI_EE", "ROUND(SI_BASE * 0.08, 0, \"HALF_UP\")");
        f.put("HI_EE", "ROUND(SI_BASE * 0.015, 0, \"HALF_UP\")");
        f.put("UI_EE", "ROUND(SI_BASE * 0.01, 0, \"HALF_UP\")");
        f.put("TU_FEE", "IF(EMP(\"is_trade_union_member\"), MIN(ROUND(SI_BASE * 0.01, 0, \"HALF_UP\"), 234000), 0)");
        f.put("EXEMPT", "MEAL + (OT_WD + OT_RD) / 3");
        f.put("TAXABLE", "GROSS - EXEMPT");
        f.put("ASSESSABLE", "MAX(0, GROSS - EXEMPT - SI_EE - HI_EE - UI_EE - 15500000 - EMP(\"dependant_count\")"
                + " * 6200000)");
        f.put("PIT", "ROUND(BRACKET(ASSESSABLE, \"PIT\", \"PROGRESSIVE\"), 0, \"HALF_UP\")");
        f.put("YTD_GROSS", "YTD(\"GROSS\") + GROSS");
        f.put("ADVANCE", "INPUT(\"ADVANCE\")");
        f.put("NET_PAY", "ROUND(GROSS - SI_EE - HI_EE - UI_EE - TU_FEE - PIT - ADVANCE, -3, \"HALF_UP\")");
        assertThat(f).hasSize(COMPONENTS);
        return f;
    }

    static MapFormulaContext context(BigDecimal basic) {
        MapFormulaContext c = new MapFormulaContext().element("BASIC", basic.toPlainString())
                .att("WORKED_DAYS", "24").att("OT_HOURS.OT-WD", "10").att("OT_HOURS.OT-RD", "4")
                .att("NIGHT_HOURS", "16").att("SHIFT_COUNT.NIGHT", "6").att("MEAL_ELIGIBLE_DAYS", "24")
                .att("LATE_COUNT", "0").att("UNPAID_DAYS", "0").att("LATE_MIN", "0")
                .input("SALES", "250000000").input("ADVANCE", "1000000")
                .param("pit.meal_cap", "730000").param("si.cap", "46800000")
                .emp(EmployeeAttribute.GRADE_CODE, "G3").emp(EmployeeAttribute.STEP_CODE, "S2")
                .emp(EmployeeAttribute.EMPLOYEE_CATEGORY, "FACTORY")
                .emp(EmployeeAttribute.HIRE_DATE, java.time.LocalDate.of(2020, 6, 15))
                .emp(EmployeeAttribute.IS_TRADE_UNION_MEMBER, true)
                .emp(EmployeeAttribute.DEPENDANT_COUNT, BigDecimal.ONE)
                .table("SCALE", List.of(YflType.TEXT, YflType.TEXT), YflType.DECIMAL,
                        Map.of("G3|S2", new BigDecimal("8800000")))
                .table("SHIFT_RATE", List.of(YflType.TEXT), YflType.DECIMAL, Map.of("NIGHT", new BigDecimal("50000")))
                .bands("COMMISSION", List.of(new Band(BigDecimal.ZERO, new BigDecimal("100000000"),
                        new BigDecimal("0.01"), null), new Band(new BigDecimal("100000000"), null,
                        new BigDecimal("0.02"), null)))
                .bands("PIT", List.of(new Band(BigDecimal.ZERO, new BigDecimal("10000000"), new BigDecimal("0.05"),
                        null), new Band(new BigDecimal("10000000"), new BigDecimal("30000000"),
                        new BigDecimal("0.10"), null), new Band(new BigDecimal("30000000"), null,
                        new BigDecimal("0.20"), null)));
        CODES.forEach(c::component);
        return c;
    }
}

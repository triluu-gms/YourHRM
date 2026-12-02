package vn.yourhrm.payroll.internal.domain.formula;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.expression.CompileResult;
import vn.yourhrm.shared.expression.FunctionDef;
import vn.yourhrm.shared.expression.StandardFunctions;
import vn.yourhrm.shared.expression.Yfl;
import vn.yourhrm.shared.expression.YflType;

/** The payroll function set (US-PAY-003/004) beyond the golden scenarios. */
class PayrollFunctionsTest {

    @Test
    void theSetHasTheGenericAndThePayrollFunctionsAndBareCodesMeanElement() {
        Set<String> names = PayrollFunctions.SET.functions().stream().map(FunctionDef::name)
                .collect(Collectors.toSet());
        assertThat(names).containsAll(StandardFunctions.SET.functions().stream().map(FunctionDef::name).toList());
        assertThat(names).contains("ELEMENT", "PARAM", "ATT", "INPUT", "EMP", "YTD", "LOOKUP", "BRACKET", "PRORATE",
                "STD_DAYS", "STD_HOURS", "SEGMENT_DAYS", "PERIOD_START", "PERIOD_END", "SEGMENT_START", "SEGMENT_END");
        assertThat(PayrollFunctions.SET.bareReference()).isEqualTo("ELEMENT");
    }

    @Test
    void everyFunctionIsDocumentedInVietnameseAndEnglish() {
        for (FunctionDef f : PayrollFunctions.SET.functions()) {
            assertThat(f.doc()).as(f.name()).isNotNull();
            assertThat(f.doc().vi()).as(f.name()).isNotBlank();
            assertThat(f.doc().en()).as(f.name()).isNotBlank();
            assertThat(f.doc().example()).as(f.name()).isNotBlank();
        }
    }

    @Test
    void everyDocumentedExampleCompilesAgainstAFullCatalog() {
        MapFormulaContext ctx = new MapFormulaContext()
                .element("BASIC", "1").element("ALLOW_MEAL", "1").element("GROSS", "1").element("DEDUCTIONS", "1")
                .element("NET_DIFF", "1").element("SALES_AMOUNT", "1").input("BONUS_KPI", "1")
                .param("pit.meal_allowance_cap", "730000").att("WORKED_DAYS", "1")
                .ytd("UNIFORM_EXEMPT_YTD", "0")
                .table("SCALE_OFFICE", List.of(YflType.TEXT, YflType.TEXT), YflType.DECIMAL, java.util.Map.of())
                .bands("COMMISSION_TIERS", List.of(new Band(BigDecimal.ZERO, null, BigDecimal.ONE, null)));
        for (FunctionDef f : PayrollFunctions.SET.functions()) {
            CompileResult r = Yfl.compile(f.doc().example(), PayrollFunctions.SET, ctx.catalog(), null);
            assertThat(r.errors()).as("example of %s: %s", f.name(), f.doc().example()).isEmpty();
        }
    }

    @Test
    void referenceKindsAreTheDependencyPrefixes() {
        assertThat(PayrollFunctions.KINDS).containsExactlyInAnyOrder("ELEMENT", "PARAM", "ATT", "INPUT", "EMP", "YTD",
                "TABLE", "BANDS");
    }

    @Test
    void lookupKeysAreCanonicalByValue() {
        assertThat(LookupKeys.canonical(new BigDecimal("2.50"))).isEqualTo("2.5");
        assertThat(LookupKeys.canonical(new BigDecimal("2"))).isEqualTo("2");
        assertThat(LookupKeys.canonical(new BigDecimal("2.000"))).isEqualTo("2");
        assertThat(LookupKeys.canonical(new BigDecimal("1E+3"))).isEqualTo("1000");
        assertThat(LookupKeys.canonical(new BigDecimal("0.00"))).isEqualTo("0");
        assertThat(LookupKeys.canonical("G3")).isEqualTo("G3");
        assertThat(LookupKeys.canonical(Boolean.TRUE)).isEqualTo("TRUE");
    }

    @Test
    void bandTablesMustBeOrderedContiguousAndOpenOnlyAtTheEnd() {
        Band a = new Band(BigDecimal.ZERO, BigDecimal.TEN, BigDecimal.ONE, null);
        Band b = new Band(BigDecimal.TEN, null, BigDecimal.ONE, null);
        assertThat(Band.problems(List.of(a, b))).isEmpty();
        assertThat(Band.problems(List.of())).containsExactly("NO_BANDS");
        Band gap = new Band(new BigDecimal("11"), null, BigDecimal.ONE, null);
        assertThat(Band.problems(List.of(a, gap))).containsExactly("GAP:1");
        Band overlap = new Band(new BigDecimal("5"), null, BigDecimal.ONE, null);
        assertThat(Band.problems(List.of(a, overlap))).containsExactly("OVERLAP:1");
        assertThat(Band.problems(List.of(b, a))).contains("OPEN_BAND_NOT_LAST:0");
        assertThatThrownBy(() -> new Band(BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void employeeAttributesAreAllowListedAndTyped() {
        assertThat(EmployeeAttribute.byCode("hire_date")).hasValue(EmployeeAttribute.HIRE_DATE);
        assertThat(EmployeeAttribute.byCode("tax_code")).isEmpty();          // P3, never reachable
        assertThat(EmployeeAttribute.byCode("national_id")).isEmpty();
        assertThat(EmployeeAttribute.AGREED_SALARY.type()).isEqualTo(YflType.DECIMAL);
        assertThat(EmployeeAttribute.END_DATE.required()).isFalse();
        assertThat(EmployeeAttribute.PAY_BASIS.required()).isTrue();
    }

    @Test
    void theRunUsesOneCompiledFormulaForManyEmployees() {
        var compiled = Yfl.compile("ROUND(BASIC / STD_DAYS() * ATT(\"WORKED_DAYS\"), 0, \"HALF_UP\")",
                PayrollFunctions.SET, new MapFormulaContext().element("BASIC", "0").att("WORKED_DAYS", "0").catalog(),
                YflType.DECIMAL).orThrow();
        for (int i = 1; i <= 50; i++) {
            MapFormulaContext e = new MapFormulaContext().element("BASIC", Integer.toString(i * 1_000_000))
                    .att("WORKED_DAYS", "26");
            assertThat((BigDecimal) compiled.evaluate(e)).isEqualByComparingTo(BigDecimal.valueOf(i * 1_000_000L));
        }
    }
}

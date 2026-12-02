package vn.yourhrm.payroll.internal.domain.lookup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.lookup.LookupRules.RowInput;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.expression.YflType;

/** US-PAY-004: table definitions, typed rows in canonical form, bands and the frozen hash. */
class LookupRulesTest {

    static final LookupTableDef SCALE = LookupRules.definition("scale_office", "Thang lương VP", null, "keyed",
            List.of("TEXT", "TEXT"), "DECIMAL");
    static final LookupTableDef REGION = LookupRules.definition("REGION_MIN", "Lương tối thiểu vùng", null, "KEYED",
            List.of("INTEGER"), "DECIMAL");
    static final LookupTableDef BANDS = LookupRules.definition("PIT_EXAMPLE", "Biểu thuế", null, "BANDS", null, null);

    static RowInput row(String value, String... keys) {
        return new RowInput(List.of(keys), value, null, null, null, null);
    }

    static RowInput band(String from, String to, String rate) {
        return new RowInput(null, null, new BigDecimal(from), to == null ? null : new BigDecimal(to),
                new BigDecimal(rate), null);
    }

    @Test
    void definitions() {
        assertThat(SCALE.code()).isEqualTo("SCALE_OFFICE");
        assertThat(SCALE.kind()).isEqualTo(LookupTableDef.Kind.KEYED);
        assertThat(SCALE.keyTypes()).containsExactly(YflType.TEXT, YflType.TEXT);
        assertThat(SCALE.referenceKind()).isEqualTo("TABLE");
        assertThat(BANDS.referenceKind()).isEqualTo("BANDS");
        assertThat(BANDS.valueType()).isEqualTo(YflType.DECIMAL);
        assertThatThrownBy(() -> LookupRules.definition("X", "n", null, "KEYED", List.of("TEXT"), null))
                .isInstanceOf(ApiException.class);                                   // code too short
        assertThatThrownBy(() -> LookupRules.definition("T1", "n", null, "KEYED", List.of(), null))
                .isInstanceOf(ApiException.class);                                   // no key
        assertThatThrownBy(() -> LookupRules.definition("T1", "n", null, "KEYED",
                List.of("TEXT", "TEXT", "TEXT", "TEXT"), null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> LookupRules.definition("T1", "n", null, "KEYED", List.of("DATE"), null))
                .isInstanceOf(ApiException.class);                                   // keys are text or numbers
        assertThatThrownBy(() -> LookupRules.definition("T1", "n", null, "BANDS", List.of("TEXT"), null))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> LookupRules.definition("T1", "n", null, "GRID", List.of("TEXT"), null))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void keyedRowsAreTypedAndCanonical() {
        List<LookupRow> rows = LookupRules.rows(REGION, List.of(row("4960000", "1"), row("4410000.00", "2.0")));
        assertThat(rows).extracting(LookupRow::joinedKeys).containsExactly("1", "2");
        assertThat((BigDecimal) rows.get(1).value()).isEqualByComparingTo("4410000");
        List<LookupRow> scale = LookupRules.rows(SCALE, List.of(row("8000000", " G3 ", "S1")));
        assertThat(scale.getFirst().keys()).containsExactly("G3", "S1");
    }

    @Test
    void keyedRowProblemsAreAllReportedWithTheirRowNumbers() {
        assertThatThrownBy(() -> LookupRules.rows(REGION, List.of(
                row("1", "1"),
                row("2", "1.5"),          // not a whole number
                row("3", "1.0"),          // same key as row 1
                row("x", "3"),            // value is not a number
                row("4"),                 // missing key
                row("5,5", "4"))))        // decimal comma
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getMessage()).contains("5 row(s) are invalid").contains("row 2");
                    @SuppressWarnings("unchecked")
                    List<java.util.Map<String, Object>> problems = (List<java.util.Map<String, Object>>) e.properties().get("problems");
                    assertThat(problems).extracting(p -> p.get("row")).containsExactly(2, 3, 4, 5, 6);
                    assertThat(String.valueOf(problems.get(1).get("message"))).contains("Same keys as row 1");
                });
    }

    @Test
    void valuesOfEveryType() {
        LookupTableDef text = LookupRules.definition("LABEL", "n", null, "KEYED", List.of("TEXT"), "TEXT");
        LookupTableDef bool = LookupRules.definition("FLAG", "n", null, "KEYED", List.of("TEXT"), "BOOLEAN");
        LookupTableDef integer = LookupRules.definition("COUNT", "n", null, "KEYED", List.of("DECIMAL"), "INTEGER");
        assertThat(LookupRules.rows(text, List.of(row("Senior", "G3"))).getFirst().value()).isEqualTo("Senior");
        assertThat(LookupRules.rows(bool, List.of(row("true", "A"))).getFirst().value()).isEqualTo(true);
        assertThat(LookupRules.rows(integer, List.of(row("3", "2.5"))).getFirst().joinedKeys()).isEqualTo("2.5");
        assertThatThrownBy(() -> LookupRules.rows(bool, List.of(row("yes", "A")))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> LookupRules.rows(integer, List.of(row("3.5", "1"))))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> LookupRules.rows(text, List.of(row("x".repeat(201), "A"))))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> LookupRules.rows(REGION, List.of(row("1E+30", "1"))))
                .isInstanceOf(ApiException.class);                                   // out of range
    }

    @Test
    void aVersionNeedsRowsAndNotTooMany() {
        assertThatThrownBy(() -> LookupRules.rows(REGION, List.of())).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> LookupRules.rows(REGION, null)).isInstanceOf(ApiException.class);
    }

    @Test
    void bandsAreSortedAndMustBeContiguous() {
        List<LookupRow> rows = LookupRules.rows(BANDS, List.of(band("10000000", null, "0.10"),
                band("0", "10000000", "0.05")));
        assertThat(rows).extracting(r -> r.band().from().toPlainString()).containsExactly("0", "10000000");
        assertThatThrownBy(() -> LookupRules.rows(BANDS, List.of(band("0", "10", "0.05"),
                band("11", null, "0.1")))).isInstanceOf(ApiException.class);       // gap
        assertThatThrownBy(() -> LookupRules.rows(BANDS, List.of(band("0", null, "0.05"),
                band("10", null, "0.1")))).isInstanceOf(ApiException.class);       // open band not last
        assertThatThrownBy(() -> LookupRules.rows(BANDS, List.of(row("1", "A"))))
                .isInstanceOf(ApiException.class);                                   // keys on a band table
        assertThatThrownBy(() -> LookupRules.rows(REGION, List.of(band("0", null, "1"))))
                .isInstanceOf(ApiException.class);                                   // bands on a keyed table
    }

    @Test
    void theRowHashIsCanonical() {
        String a = LookupRules.rowsSha256(REGION, LookupRules.rows(REGION, List.of(row("4960000", "1"),
                row("4410000", "2"))));
        String b = LookupRules.rowsSha256(REGION, LookupRules.rows(REGION, List.of(row("4410000.000", "2.0"),
                row("4960000", "1"))));
        String c = LookupRules.rowsSha256(REGION, LookupRules.rows(REGION, List.of(row("4960000", "1"),
                row("4410001", "2"))));
        assertThat(a).matches("[0-9a-f]{64}").isEqualTo(b).isNotEqualTo(c);
        String bands1 = LookupRules.rowsSha256(BANDS, LookupRules.rows(BANDS, List.of(band("0", "10", "0.05"),
                band("10", null, "0.1"))));
        String bands2 = LookupRules.rowsSha256(BANDS, LookupRules.rows(BANDS, List.of(band("10", null, "0.10"),
                band("0.0", "10", "0.050"))));
        assertThat(bands1).isEqualTo(bands2);
    }
}

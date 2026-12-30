package vn.yourhrm.saas.internal.domain.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.analytics.Aggregation.Filter;
import vn.yourhrm.saas.internal.domain.analytics.Aggregation.Measure;
import vn.yourhrm.saas.internal.domain.analytics.Aggregation.Spec;
import vn.yourhrm.saas.internal.domain.reporting.Cells;

/** BR-SAAS-049 engine: closed-list spec, grouping, aggregates, masking kept. */
class AggregationTest {

    static final List<String> COLS = List.of("unit", "gender", "salary", "hireDate");
    static final List<List<Object>> ROWS = List.of(
            List.of("A", "F", new BigDecimal("10000000"), LocalDate.of(2024, 1, 1)),
            List.of("A", "M", new BigDecimal("12000000"), LocalDate.of(2025, 3, 1)),
            List.of("B", "F", new BigDecimal("9000000"), LocalDate.of(2025, 6, 1)));

    @Test
    void groupsAndAggregates() {
        Aggregation.Result r = Aggregation.run(new Spec(List.of("unit"), List.of(new Measure(null, "COUNT"),
                new Measure("salary", "SUM"), new Measure("salary", "AVG")), List.of(), null, false, 100), COLS, ROWS);
        assertThat(r.columns()).containsExactly("unit", "COUNT", "SUM(salary)", "AVG(salary)");
        assertThat(r.rows()).containsExactly(
                List.of("A", 2L, new BigDecimal("22000000"), new BigDecimal("1.1E+7")),
                List.of("B", 1L, new BigDecimal("9000000"), new BigDecimal("9E+6")));
    }

    @Test
    void filtersSortsAndLimits() {
        Aggregation.Result r = Aggregation.run(new Spec(List.of("gender"), List.of(new Measure(null, "COUNT")),
                List.of(new Filter("hireDate", "GE", "2025-01-01")), "COUNT", true, 1), COLS, ROWS);
        assertThat(r.rows()).hasSize(1);
        assertThat(r.truncated()).isTrue();
        assertThat(Aggregation.run(new Spec(List.of(), List.of(), List.of(new Filter("unit", "EQ", "B")), null,
                false, 10), COLS, ROWS).rows()).hasSize(1);
    }

    @Test
    void aMaskedColumnStaysMasked() {
        List<List<Object>> masked = ROWS.stream().map(r -> List.of(r.get(0), r.get(1), (Object) Cells.MASKED,
                r.get(3))).toList();
        Aggregation.Result r = Aggregation.run(new Spec(List.of("unit"), List.of(new Measure("salary", "SUM")),
                List.of(), null, false, 10), COLS, masked);
        assertThat(r.rows()).allMatch(row -> Cells.MASKED.equals(row.get(1)));
    }

    @Test
    void refusesUnknownColumnsAndOperators() {
        assertThat(Aggregation.problem(new Spec(List.of("salary; drop table x"), List.of(), List.of(), null, false,
                10), COLS)).contains("Unknown column");
        assertThat(Aggregation.problem(new Spec(List.of(), List.of(new Measure("salary", "MEDIAN")), List.of(),
                null, false, 10), COLS)).contains("Unknown aggregate");
        assertThat(Aggregation.problem(new Spec(List.of(), List.of(), List.of(new Filter("unit", "LIKE", "%")),
                null, false, 10), COLS)).contains("Unknown operator");
        assertThatThrownBy(() -> Aggregation.run(new Spec(List.of("a", "b", "c"), List.of(), List.of(), null, false,
                10), COLS, ROWS)).isInstanceOf(IllegalArgumentException.class);
    }
}

package vn.yourhrm.saas.internal.domain.legal;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.legal.PackContentDiff.Entry;

class PackContentDiffTest {

    static Entry e(String key, String from, String to, Object value) {
        return new Entry(key, LocalDate.parse(from), to == null ? null : LocalDate.parse(to), value, Map.of());
    }

    @Test
    void reCuttingAPeriodWithTheSameValueIsNoChange() {
        var before = List.of(e("A", "2026-01-01", null, new BigDecimal("5000000")));
        var after = List.of(e("A", "2026-01-01", "2026-07-01", new BigDecimal("5000000.00")),
                e("A", "2026-07-01", null, new BigDecimal("5000000")));
        assertThat(PackContentDiff.of(before, after).changedKeys()).isEmpty();
    }

    @Test
    void aNewValueFromJulyChangesFromJuly() {
        var before = List.of(e("A", "2026-01-01", null, 1), e("B", "2025-01-01", null, "x"));
        var after = List.of(e("A", "2026-01-01", "2026-07-01", 1), e("A", "2026-07-01", null, 2),
                e("B", "2025-01-01", null, "x"), e("C", "2027-01-01", null, true));
        var d = PackContentDiff.of(before, after);
        assertThat(d.changedKeys()).containsExactly("A", "C");
        assertThat(d.effectiveDate()).isEqualTo(LocalDate.of(2026, 7, 1));
    }

    @Test
    void removedKeysAndRowsCount() {
        var before = List.of(e("A", "2025-01-01", null, 1),
                new Entry("M", LocalDate.of(2025, 1, 1), null, Map.of(), Map.of("01", Map.of("r", "I"))));
        var after = List.of(new Entry("M", LocalDate.of(2025, 1, 1), null, Map.of(), Map.of("01", Map.of("r", "II"))));
        var d = PackContentDiff.of(before, after);
        assertThat(d.changedKeys()).containsExactly("A", "M");
        assertThat(d.effectiveDate()).isEqualTo(LocalDate.of(2025, 1, 1));
    }
}

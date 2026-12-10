package vn.yourhrm.saas.internal.application.legal;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.legal.ParamOverride;

class OverrideChangesTest {

    static ParamOverride line(String key, String from, Object value) {
        return new ParamOverride(UUID.randomUUID(), UUID.randomUUID(), key, null, null, LocalDate.parse(from), null,
                value, "why", null);
    }

    @Test
    void firstSetChangesEveryKey() {
        var c = OverrideSetService.changes(List.of(), List.of(line("B", "2026-03-01", 1), line("A", "2026-01-01", 2)));
        assertThat(c.keys()).containsExactly("A", "B");
        assertThat(c.effectiveDate()).isEqualTo(LocalDate.of(2026, 1, 1));
    }

    @Test
    void unchangedLinesAreIgnoredAndRemovalsCount() {
        var before = List.of(line("A", "2025-01-01", new BigDecimal("0.10")), line("B", "2025-06-01", "x"),
                line("C", "2025-02-01", true));
        var after = List.of(line("A", "2025-01-01", new BigDecimal("0.1")), line("B", "2026-01-01", "x"));
        var c = OverrideSetService.changes(before, after);
        assertThat(c.keys()).containsExactly("B", "C");
        assertThat(c.effectiveDate()).isEqualTo(LocalDate.of(2025, 2, 1));
        assertThat(OverrideSetService.changes(before, before).keys()).isEmpty();
        assertThat(OverrideSetService.changes(before, before).effectiveDate()).isNull();
        assertThat(c.tenantWide()).isTrue();                          // TENANT-level lines changed
    }

    @Test
    void changedLegalEntityLinesNameTheirLegalEntities() {
        UUID le1 = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
        UUID le2 = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
        UUID le3 = UUID.fromString("00000000-0000-0000-0000-0000000000a3");
        var same = scoped("A", le3, null, 5);
        var before = List.of(scoped("A", le1, null, 1), same, line("T", "2025-01-01", 9));
        var after = List.of(scoped("A", le1, null, 2), same, scoped("B", le2, UUID.randomUUID(), 3),
                line("T", "2025-01-01", 9));
        var c = OverrideSetService.changes(before, after);
        assertThat(c.keys()).containsExactly("A", "B");
        assertThat(c.tenantWide()).isFalse();
        assertThat(c.legalEntityIds()).containsExactly(le1, le2);    // le3 unchanged, T unchanged
    }

    static ParamOverride scoped(String key, UUID le, UUID location, Object value) {
        return new ParamOverride(UUID.randomUUID(), UUID.randomUUID(), key, le, location, LocalDate.parse("2026-01-01"),
                null, value, "why", null);
    }
}

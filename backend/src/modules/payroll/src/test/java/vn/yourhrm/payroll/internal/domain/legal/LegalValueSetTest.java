package vn.yourhrm.payroll.internal.domain.legal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.legal.LegalValueSet.Read;
import vn.yourhrm.payroll.internal.domain.legal.LegalValueSet.Resolved;

/** US-PAY-024: the legal section of a run config snapshot. */
class LegalValueSetTest {

    static final UUID LE = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    static final UUID PACK = UUID.fromString("018f0000-0000-7000-8000-0000000000aa");
    static final LocalDate FROM = LocalDate.of(2027, 1, 1);
    static final LocalDate TO = LocalDate.of(2027, 1, 31);

    static Resolved pack(Object v) {
        return new Resolved(v, PACK, 3, false);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> value(LegalValueSet.Built b, String key) {
        return (Map<String, Object>) ((Map<String, Object>) b.payload().get("values")).get(key);
    }

    @Test
    void stampsThePackAndKeepsBothValuesOfAMidPeriodChange() {
        LegalValueSet.Built b = LegalValueSet.build(LE, FROM, TO, List.of(
                new Read("B.CAP", pack(new BigDecimal("730000.00")), pack(800000)),
                new Read("A.RATE", pack(new BigDecimal("0.0800")), pack(new BigDecimal("0.08")))));
        assertThat(b.complete()).isTrue();
        assertThat(b.packId()).isEqualTo(PACK);
        assertThat(b.packVersion()).isEqualTo(3);
        assertThat(b.midPeriodChanges()).containsExactly("B.CAP");
        assertThat(value(b, "A.RATE")).containsEntry("value", "0.08").doesNotContainKey("valueAtStart");
        assertThat(value(b, "B.CAP")).containsEntry("value", "800000").containsEntry("valueAtStart", "730000");
        @SuppressWarnings("unchecked")
        Map<String, Object> values = (Map<String, Object>) b.payload().get("values");
        assertThat(List.copyOf(values.keySet())).containsExactly("A.RATE", "B.CAP");
    }

    @Test
    void aKeyUndefinedOnEitherDayIsMissing() {
        LegalValueSet.Built b = LegalValueSet.build(LE, FROM, TO, List.of(
                new Read("X", null, pack(1)), new Read("Y", pack(1), pack(1))));
        assertThat(b.missing()).containsExactly("X");
        assertThat(b.complete()).isFalse();
    }

    @Test
    void overridesAreFlaggedAndTwoPacksAreRefused() {
        LegalValueSet.Built b = LegalValueSet.build(LE, FROM, TO, List.of(
                new Read("O", new Resolved(15, PACK, 3, true), new Resolved(15, PACK, 3, true))));
        assertThat(b.overridden()).containsExactly("O");
        assertThat(b.packId()).isEqualTo(PACK);
        assertThatThrownBy(() -> LegalValueSet.build(LE, FROM, TO, List.of(
                new Read("A", pack(1), pack(1)),
                new Read("B", new Resolved(1, UUID.randomUUID(), 1, false), pack(1)))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("two packs");
    }
}

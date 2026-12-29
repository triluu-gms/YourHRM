package vn.yourhrm.core.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.core.api.Positions.ControlResult;
import vn.yourhrm.core.internal.application.PositionService.Seat;

/** CORE-P2-38: the single position-control rule People follows ({@link PositionService#decide}). */
class PositionControlRuleTest {

    static final UUID LE = UUID.randomUUID();
    static final UUID OTHER_LE = UUID.randomUUID();
    static final UUID POS = UUID.randomUUID();
    static final UUID UNIT = UUID.randomUUID();
    static final LocalDate DAY = LocalDate.of(2026, 12, 24);

    static ControlResult check(String mode, UUID position, Seat seat, String filled, String wanted) {
        return PositionService.decide(mode, LE, position, seat, filled == null ? null : new BigDecimal(filled),
                new BigDecimal(wanted), DAY, seat == null ? null : UNIT);
    }

    static Seat seat(String status, String budget) {
        return new Seat(LE, status, new BigDecimal(budget));
    }

    @Test
    void noPositionIsBlockedOnlyInStrict() {
        assertThat(check("STRICT", null, null, null, "1").decision()).isEqualTo("BLOCK");
        assertThat(check("STRICT", null, null, null, "1").reasons()).containsExactly("position-required");
        assertThat(check("SOFT", null, null, null, "1").decision()).isEqualTo("OK");
        assertThat(check("OFF", null, null, null, "1").decision()).isEqualTo("OK");
    }

    @Test
    void integrityProblemsBlockInEveryMode() {
        for (String mode : new String[] {"OFF", "SOFT", "STRICT"}) {
            assertThat(check(mode, POS, null, null, "1").reasons()).containsExactly("unknown-position");
            assertThat(check(mode, POS, null, null, "1").blocked()).isTrue();
            ControlResult other = PositionService.decide(mode, LE, POS, new Seat(OTHER_LE, "ACTIVE", BigDecimal.TEN),
                    BigDecimal.ZERO, BigDecimal.ONE, DAY, UNIT);
            assertThat(other.reasons()).containsExactly("position-other-legal-entity");
            assertThat(other.blocked()).isTrue();
            assertThat(other.positionLegalEntityId()).isEqualTo(OTHER_LE);
            assertThat(check(mode, POS, seat("CLOSED", "1"), "0", "1").reasons()).containsExactly("position-closed");
            assertThat(check(mode, POS, seat("CLOSED", "1"), "0", "1").blocked()).isTrue();
        }
        // no legal entity given: nothing to compare
        assertThat(PositionService.decide("STRICT", null, POS, seat("ACTIVE", "1"), BigDecimal.ZERO, BigDecimal.ONE,
                DAY, UNIT).decision()).isEqualTo("OK");
    }

    @Test
    void budgetAndStatusFollowTheMode() {
        ControlResult full = check("SOFT", POS, seat("ACTIVE", "2"), "1.5", "1");
        assertThat(full.decision()).isEqualTo("WARN");
        assertThat(full.warning()).isTrue();
        assertThat(full.reasons()).containsExactly("position-full");
        assertThat(full.remainingFte()).isEqualByComparingTo("0.5");
        assertThat(full.requestedFte()).isEqualByComparingTo("1");
        assertThat(full.asOf()).isEqualTo(DAY);
        assertThat(full.positionId()).isEqualTo(POS);
        assertThat(full.positionOrgUnitId()).isEqualTo(UNIT);
        assertThat(full.positionStatus()).isEqualTo("ACTIVE");
        assertThat(check("STRICT", POS, seat("ACTIVE", "2"), "1.5", "1").decision()).isEqualTo("BLOCK");
        assertThat(check("STRICT", POS, seat("ACTIVE", "2"), "1.5", "0.5").decision()).isEqualTo("OK");

        ControlResult frozenAndFull = check("STRICT", POS, seat("FROZEN", "1"), "1", "1");
        assertThat(frozenAndFull.reasons()).containsExactly("position-frozen", "position-full");
        assertThat(check("SOFT", POS, seat("PROPOSED", "1"), "0", "1").reasons()).containsExactly("position-not-active");
        // OFF: control reasons are not reported, holders not looked up
        ControlResult off = check("OFF", POS, seat("FROZEN", "1"), null, "1");
        assertThat(off.decision()).isEqualTo("OK");
        assertThat(off.reasons()).isEmpty();
        assertThat(off.filledFte()).isNull();
        assertThat(off.fteBudget()).isEqualByComparingTo("1");
    }

    @Test
    void integrityWinsOverControl() {
        ControlResult r = PositionService.decide("SOFT", LE, POS, new Seat(OTHER_LE, "FROZEN", BigDecimal.ONE),
                BigDecimal.ONE, BigDecimal.ONE, DAY, UNIT);
        assertThat(r.reasons()).containsExactly("position-other-legal-entity", "position-frozen", "position-full");
        assertThat(r.decision()).isEqualTo("BLOCK");
    }
}

package vn.yourhrm.payroll.internal.domain.component;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Decision PAY-P2-27: the PIT / SI / trade-union flags of ADVANCE_PAY are locked; other codes are free. */
class LockedFlagsTest {

    @Test
    void seededFlagsComplyAndChangesAreNamed() {
        assertThat(LockedFlags.violations("ADVANCE_PAY", LockedFlags.ADVANCE_PAY_FLAGS)).isEmpty();
        assertThat(LockedFlags.violations("ADVANCE_PAY", TreatmentFlags.DEFAULT)).containsExactly("pitTreatment");
        TreatmentFlags insured = new TreatmentFlags(LockedFlags.ADVANCE_PAY_FLAGS.pit(),
                new TreatmentFlags.Bases(true, true, true, false, false, false),
                LockedFlags.ADVANCE_PAY_FLAGS.proration(), LockedFlags.ADVANCE_PAY_FLAGS.grossNet());
        assertThat(LockedFlags.violations("ADVANCE_PAY", insured)).containsExactly("siBasis", "tuBasis");
        assertThat(LockedFlags.violations("MEAL", TreatmentFlags.DEFAULT)).isEmpty();
        assertThat(LockedFlags.locked("ADVANCE_PAY")).isTrue();
        assertThat(LockedFlags.locked("BONUS")).isFalse();
    }
}

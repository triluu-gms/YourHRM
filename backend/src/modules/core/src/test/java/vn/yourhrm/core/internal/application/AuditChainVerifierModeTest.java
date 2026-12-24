package vn.yourhrm.core.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** CORE-P2-25: incremental chain verification every day, FULL on the configured day (default Sunday). */
class AuditChainVerifierModeTest {

    private static final LocalDate SUNDAY = LocalDate.of(2026, 12, 27);

    @Test
    void sundayIsFullAndOtherDaysAreIncrementalByDefault() {
        assertThat(AuditChainVerifier.scheduledMode("SUNDAY", SUNDAY)).isEqualTo(AuditChainVerifier.FULL);
        for (int i = 1; i <= 6; i++) {
            assertThat(AuditChainVerifier.scheduledMode("SUNDAY", SUNDAY.plusDays(i)))
                    .isEqualTo(AuditChainVerifier.INCREMENTAL);
        }
        assertThat(AuditChainVerifier.scheduledMode(null, SUNDAY)).isEqualTo(AuditChainVerifier.FULL);
        assertThat(AuditChainVerifier.scheduledMode("", SUNDAY.plusDays(1))).isEqualTo(AuditChainVerifier.INCREMENTAL);
    }

    @Test
    void anotherDayOrAllCanBeConfigured() {
        assertThat(AuditChainVerifier.scheduledMode("wednesday", SUNDAY.plusDays(3))).isEqualTo(AuditChainVerifier.FULL);
        assertThat(AuditChainVerifier.scheduledMode("WEDNESDAY", SUNDAY)).isEqualTo(AuditChainVerifier.INCREMENTAL);
        assertThat(AuditChainVerifier.scheduledMode("ALL", SUNDAY.plusDays(2))).isEqualTo(AuditChainVerifier.FULL);
        assertThatThrownBy(() -> AuditChainVerifier.scheduledMode("SUNDY", SUNDAY))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

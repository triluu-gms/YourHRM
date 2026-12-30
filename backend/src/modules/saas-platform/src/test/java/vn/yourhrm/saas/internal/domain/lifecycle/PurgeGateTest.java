package vn.yourhrm.saas.internal.domain.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PurgeGateTest {

    @Test
    void aLiveCustomerTenantIsBlockedUntilLegalDecidesD08() {
        Instant activated = Instant.parse("2026-01-05T00:00:00Z");
        assertThat(PurgeGate.blockedPendingLegal(true, false, activated)).isTrue();
        assertThat(PurgeGate.blockedPendingLegal(true, true, activated)).as("sandbox").isFalse();
        assertThat(PurgeGate.blockedPendingLegal(true, false, null)).as("trial never activated").isFalse();
        assertThat(PurgeGate.blockedPendingLegal(false, false, activated)).as("flag off").isFalse();
    }

    @Test
    void everyDeployedStoreNeedsAParticipantD10() {
        assertThat(PurgeGate.uncovered(List.of(), List.of(), false)).isEmpty();
        assertThat(PurgeGate.uncovered(List.of(" Valkey ", "object-storage", "reporting-store"), List.of("valkey"),
                true)).containsExactly("reporting-store");
        assertThat(PurgeGate.uncovered(List.of("object-storage"), List.of(), false)).containsExactly("object-storage");
    }

    @Test
    void theCertificateListsOnlyStoresThatAreNotDeployedAndNotesSearch() {
        Map<String, Object> purged = new LinkedHashMap<>();
        purged.put("object-storage", 3);
        purged.put("local-cache", 4L);
        assertThat(PurgeGate.notCovered(purged.keySet())).containsExactly(
                "valkey: not deployed in this environment", "reporting-store: not deployed in this environment");
        assertThat(PurgeGate.coverage(purged)).containsEntry("object-storage", 3)
                .containsEntry("search", PurgeGate.SEARCH_NOTE);
    }

    @Test
    void neverAsSuperuserD11() {
        assertThat(PurgeGate.superuserProblem("yhrm_owner", false, "yhrm_platform", false)).isNull();
        assertThat(PurgeGate.superuserProblem("yhrm_owner", true, "yhrm_platform", false)).contains("yhrm_owner");
        assertThat(PurgeGate.superuserProblem("yhrm_owner", false, "postgres", true)).contains("postgres");
    }
}

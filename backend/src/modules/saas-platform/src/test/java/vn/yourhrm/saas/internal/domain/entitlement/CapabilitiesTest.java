package vn.yourhrm.saas.internal.domain.entitlement;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CapabilitiesTest {

    static final LocalDate D = LocalDate.of(2026, 3, 1);
    static final UUID LE = UUID.fromString("00000000-0000-7000-8000-000000000001");
    static final PlanTerms PLAN = new PlanTerms(UUID.randomUUID(), "ACTIVE", "PRO", 2, List.of("core", "pay"),
            Map.of("feature.x", false), Map.of("legal_entities", new BigDecimal("5")));

    static EntitlementRow row(UUID le, String key, boolean on, String limit, String source) {
        return new EntitlementRow(key, le, on, limit == null ? null : new BigDecimal(limit), source, D, null);
    }

    @Test
    void planThenTenantThenLegalEntity() {
        var rows = List.of(row(null, "feature.x", true, null, "ADDON"), row(LE, "feature.x", false, null, "OVERRIDE"));
        assertThat(Capabilities.resolve(D, null, PLAN, rows, List.of()).features().get("feature.x"))
                .isEqualTo(new Capabilities.Feature(true, "ADDON"));
        assertThat(Capabilities.resolve(D, LE, PLAN, rows, List.of()).features().get("feature.x"))
                .isEqualTo(new Capabilities.Feature(false, "OVERRIDE"));
        assertThat(Capabilities.resolve(D, null, PLAN, rows, List.of()).isEnabled("module.pay")).isTrue();
    }

    @Test
    void baselineCannotBeDisabled() {
        var c = Capabilities.resolve(D, LE, null, List.of(row(LE, "baseline.core", false, null, "OVERRIDE")),
                List.of("baseline.core"));
        assertThat(c.features().get("baseline.core")).isEqualTo(new Capabilities.Feature(true, "BASELINE"));
    }

    @Test
    void limitsFromPlanRowsAndDisabledRows() {
        assertThat(Capabilities.resolve(D, null, PLAN, List.of(), List.of()).limit("limit.legal_entities"))
                .contains(new BigDecimal("5"));
        assertThat(Capabilities.resolve(D, null, PLAN, List.of(row(null, "limit.legal_entities", true, "8", "ADDON")),
                List.of()).limit("limit.legal_entities")).contains(new BigDecimal("8"));
        assertThat(Capabilities.resolve(D, null, PLAN, List.of(row(null, "limit.legal_entities", false, "8",
                "OVERRIDE")), List.of()).limit("limit.legal_entities")).contains(BigDecimal.ZERO);
        assertThat(Capabilities.resolve(D, null, PLAN, List.of(row(null, "limit.legal_entities", true, null,
                "OVERRIDE")), List.of()).limit("limit.legal_entities")).isEmpty();
        assertThat(Capabilities.resolve(D, null, null, List.of(), List.of()).limits()).isEmpty();
    }
}

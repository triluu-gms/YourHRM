package vn.yourhrm.saas.internal.domain.legal;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OverrideBoundsTest {

    static final LocalDate JAN25 = LocalDate.of(2025, 1, 1);
    static final LocalDate JAN26 = LocalDate.of(2026, 1, 1);
    static final LocalDate JUL26 = LocalDate.of(2026, 7, 1);

    static ParamDefinition def(OverrideRule rule) {
        return new ParamDefinition("MIN_WAGE.REGION_I", "MIN_WAGE", "SCALAR", "MONEY", "VND", rule,
                rule == OverrideRule.NONE ? null : OverrideLevel.LEGAL_ENTITY, "vi", "en");
    }

    static ParamOverride ov(LocalDate from, LocalDate to, Object value) {
        return new ParamOverride(null, null, "MIN_WAGE.REGION_I", UUID.randomUUID(), null, from, to, value, "why",
                null);
    }

    static final List<DatedValue> STATUTE = List.of(
            new DatedValue(UUID.randomUUID(), JAN25, JAN26, new BigDecimal("4960000"), "Decree 74/2024"),
            new DatedValue(UUID.randomUUID(), JAN26, JUL26, new BigDecimal("5310000"), "Decree X"),
            new DatedValue(UUID.randomUUID(), JUL26, null, new BigDecimal("5600000"), "Decree Y"));

    @Test
    void floorIsCheckedAgainstEveryStatutoryValueTheOverridePeriodOverlaps() {
        assertThat(OverrideBounds.check(def(OverrideRule.FLOOR), ov(JAN26, JUL26, new BigDecimal("5500000")), STATUTE))
                .isEmpty();
        var open = OverrideBounds.check(def(OverrideRule.FLOOR), ov(JAN26, null, new BigDecimal("5500000")), STATUTE);
        assertThat(open).singleElement().satisfies(v -> {
            assertThat(v.statutoryFrom()).isEqualTo(JUL26);
            assertThat(v.statutory()).isEqualByComparingTo("5600000");
        });
        // equal to the statute is allowed
        assertThat(OverrideBounds.check(def(OverrideRule.FLOOR), ov(JAN26, JUL26, 5310000), STATUTE)).isEmpty();
    }

    @Test
    void capAllowsOnlyLowerValuesAndAnyIsNeverChecked() {
        assertThat(OverrideBounds.check(def(OverrideRule.CAP), ov(JAN25, JAN26, new BigDecimal("4000000")), STATUTE))
                .isEmpty();
        assertThat(OverrideBounds.check(def(OverrideRule.CAP), ov(JAN25, JAN26, new BigDecimal("5000000")), STATUTE))
                .hasSize(1);
        assertThat(OverrideBounds.check(def(OverrideRule.ANY), ov(JAN25, null, BigDecimal.ONE), STATUTE)).isEmpty();
    }

    @Test
    void clampKeepsTheStatuteWhenAPackMovedPastTheOverride() {
        assertThat(OverrideBounds.clamp(OverrideRule.FLOOR, new BigDecimal("5500000"), new BigDecimal("5600000")))
                .isEqualTo(new BigDecimal("5600000"));
        assertThat(OverrideBounds.clamp(OverrideRule.FLOOR, new BigDecimal("5700000"), new BigDecimal("5600000")))
                .isEqualTo(new BigDecimal("5700000"));
        assertThat(OverrideBounds.clamp(OverrideRule.CAP, new BigDecimal("48"), new BigDecimal("40")))
                .isEqualTo(new BigDecimal("40"));
        assertThat(OverrideBounds.clamp(OverrideRule.ANY, "x", "y")).isEqualTo("x");
    }

    @Test
    void levelsResolveFromTheMostGeneralToTheMostSpecific() {
        UUID le = UUID.randomUUID();
        UUID loc = UUID.randomUUID();
        assertThat(OverrideLevel.of(null, null)).isEqualTo(OverrideLevel.TENANT);
        assertThat(OverrideLevel.of(le, null)).isEqualTo(OverrideLevel.LEGAL_ENTITY);
        assertThat(OverrideLevel.of(le, loc)).isEqualTo(OverrideLevel.LOCATION);
        assertThat(OverrideLevel.LEGAL_ENTITY.allows(OverrideLevel.TENANT)).isTrue();
        assertThat(OverrideLevel.LEGAL_ENTITY.allows(OverrideLevel.LOCATION)).isFalse();

        var tenantWide = new ParamOverride(null, null, "K", null, null, JAN25, null, 1, "w", null);
        var leOnly = new ParamOverride(null, null, "K", le, null, JAN25, null, 1, "w", null);
        var locOnly = new ParamOverride(null, null, "K", le, loc, JAN25, null, 1, "w", null);
        assertThat(tenantWide.appliesTo(null, null)).isTrue();
        assertThat(leOnly.appliesTo(null, null)).isFalse();
        assertThat(leOnly.appliesTo(le, loc)).isTrue();
        assertThat(locOnly.appliesTo(le, null)).isFalse();
        assertThat(locOnly.appliesTo(le, loc)).isTrue();
    }
}

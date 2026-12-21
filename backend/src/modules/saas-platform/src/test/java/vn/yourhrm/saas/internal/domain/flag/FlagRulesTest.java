package vn.yourhrm.saas.internal.domain.flag;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.flag.FlagRules.Flag;
import vn.yourhrm.saas.internal.domain.flag.FlagRules.Target;
import vn.yourhrm.saas.internal.domain.flag.FlagRules.TenantSide;

class FlagRulesTest {

    static final LocalDate TODAY = LocalDate.of(2027, 1, 10);
    final UUID tenant = UUID.randomUUID();

    static Flag flag(boolean global, List<String> rings, List<String> plans, LocalDate from, boolean optIn, int pct,
            boolean killed) {
        return new Flag("pay.new_calc", "pay", "vi", "en", global, rings, plans, from, optIn, pct, killed,
                killed ? "incident" : null, "DATABASE");
    }

    String reason(Flag f, TenantSide t, Set<String> groups) {
        return FlagRules.decide(f, t, TODAY, () -> groups).reason();
    }

    @Test
    void killSwitchWinsOverEverything() {
        Flag f = flag(true, List.of("GENERAL"), List.of("ENTERPRISE"), TODAY, true, 100, true);
        TenantSide t = new TenantSide(tenant, "GENERAL", "ENTERPRISE", true, new Target(true, Set.of(), "x"));
        assertThat(FlagRules.decide(f, t, TODAY, null).on()).isFalse();
        assertThat(reason(f, t, null)).isEqualTo("KILLED");
    }

    @Test
    void tenantRuleThenScopesInOrder() {
        Flag f = flag(false, List.of("PILOT"), List.of("ENTERPRISE"), TODAY.plusDays(1), true, 0, false);
        assertThat(reason(f, new TenantSide(tenant, "PILOT", null, false, new Target(false, Set.of(), "x")), null))
                .isEqualTo("TENANT_OFF");
        assertThat(reason(f, new TenantSide(tenant, "GENERAL", null, false, new Target(true, Set.of(), "x")), null))
                .isEqualTo("TENANT");
        assertThat(reason(f, new TenantSide(tenant, "PILOT", null, false, null), null)).isEqualTo("RING");
        assertThat(reason(f, new TenantSide(tenant, "GENERAL", "ENTERPRISE", false, null), null)).isEqualTo("PLAN");
        assertThat(reason(f, new TenantSide(tenant, "GENERAL", "STARTER", true, null), null)).isEqualTo("OPT_IN");
        assertThat(reason(f, new TenantSide(tenant, "GENERAL", "STARTER", false, null), null)).isEqualTo("OFF");
        Flag dated = flag(false, List.of(), List.of(), TODAY, false, 0, false);
        assertThat(reason(dated, new TenantSide(tenant, "GENERAL", null, false, null), null)).isEqualTo("DATE");
        Flag global = flag(true, List.of(), List.of(), null, false, 0, false);
        assertThat(reason(global, new TenantSide(tenant, "GENERAL", null, false, null), null)).isEqualTo("GLOBAL");
    }

    @Test
    void userGroupRuleOnlyForMembersOthersFallThrough() {
        Flag f = flag(false, List.of(), List.of(), null, false, 0, false);
        TenantSide t = new TenantSide(tenant, "GENERAL", null, false, new Target(true, Set.of("HR_PILOT"), "beta"));
        assertThat(reason(f, t, Set.of("HR_PILOT", "ESS"))).isEqualTo("USER_GROUP");
        assertThat(reason(f, t, Set.of("ESS"))).isEqualTo("OFF");
        assertThat(reason(f, t, null)).isEqualTo("OFF");
    }

    @Test
    void percentageRolloutIsStableAndMonotonic() {
        List<UUID> tenants = IntStream.range(0, 2000).mapToObj(i -> UUID.randomUUID()).toList();
        long at10 = tenants.stream().filter(x -> FlagRules.decide(flag(false, List.of(), List.of(), null, false, 10,
                false), new TenantSide(x, "GENERAL", null, false, null), TODAY, null).on()).count();
        long at50 = tenants.stream().filter(x -> FlagRules.decide(flag(false, List.of(), List.of(), null, false, 50,
                false), new TenantSide(x, "GENERAL", null, false, null), TODAY, null).on()).count();
        assertThat(at10).isBetween(120L, 290L);
        assertThat(at50).isBetween(880L, 1120L);
        // raising the percentage keeps every tenant that was already in
        tenants.stream().filter(x -> FlagRules.bucket("pay.new_calc", x) < 10)
                .forEach(x -> assertThat(FlagRules.bucket("pay.new_calc", x)).isLessThan(50));
        assertThat(FlagRules.bucket("pay.new_calc", tenant)).isEqualTo(FlagRules.bucket("pay.new_calc", tenant));
        assertThat(FlagRules.decide(flag(false, List.of(), List.of(), null, false, 100, false),
                new TenantSide(tenant, "GENERAL", null, false, null), TODAY, null).reason()).isEqualTo("PERCENT");
    }
}

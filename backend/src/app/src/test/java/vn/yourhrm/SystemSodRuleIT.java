package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.core.internal.application.SodService;
import vn.yourhrm.core.internal.application.SystemRoleService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;

/**
 * PAY-P2C-12: Core seeds the system SoD rule {@code PAY_PIT_ISSUE_SIGN} (SAME_ACTOR pay.pit.declaration →
 * pay.pit_sign.execute, WARN) in new tenants (with the system roles) and in existing ones (daily job), never twice,
 * never over the tenant's own choice, and never next to a tenant rule on the same pair.
 */
class SystemSodRuleIT extends IntegrationTest {

    static final String CODE = "PAY_PIT_ISSUE_SIGN";

    @Autowired
    SystemRoleService systemRoles;

    @Autowired
    SodService sod;

    static <T> T in(UUID tenant, Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, null, "t", null), op);
    }

    private List<Map<String, Object>> rules(UUID tenant) {
        return ADMIN.queryForList("""
                select code, rule_type, permission_code_a, permission_code_b, enforcement, is_system, status
                  from core.sod_rule where tenant_id = ? and permission_code_a = 'pay.pit.declaration'
                   and permission_code_b = 'pay.pit_sign.execute'""", tenant);
    }

    @Test
    void aNewTenantGetsTheRuleAtWarnOnceAndKeepsItsOwnChoices() throws Exception {
        UUID tenant = FIX.tenant("sod-sys-new");
        in(tenant, systemRoles::syncSystemRoles);
        assertThat(rules(tenant)).singleElement().satisfies(r -> assertThat(r).containsEntry("code", CODE)
                .containsEntry("rule_type", "SAME_ACTOR").containsEntry("enforcement", "WARN")
                .containsEntry("is_system", true).containsEntry("status", "ACTIVE"));
        // idempotent
        assertThat(in(tenant, sod::seedSystemRules)).isZero();
        in(tenant, systemRoles::syncSystemRoles);
        assertThat(rules(tenant)).hasSize(1);

        // the tenant raises it to BLOCK: kept by the next seed; it cannot delete it, only deactivate it
        UUID id = ADMIN.queryForObject("select id from core.sod_rule where tenant_id = ? and code = ?", UUID.class,
                tenant, CODE);
        in(tenant, () -> sod.update(id, new SodService.RuleCommand(null, null, null, null, null, null, "BLOCK", null),
                null));
        in(tenant, systemRoles::syncIfTemplateOutdated);
        assertThat(rules(tenant)).singleElement().satisfies(r -> assertThat(r).containsEntry("enforcement", "BLOCK"));
        assertThatThrownBy(() -> in(tenant, () -> {
            sod.delete(id);
            return null;
        })).isInstanceOf(ApiException.class).hasMessageContaining("system");
        in(tenant, () -> sod.update(id, new SodService.RuleCommand(null, null, null, null, null, null, null,
                "INACTIVE"), null));
        in(tenant, sod::seedSystemRules);
        assertThat(rules(tenant)).singleElement().satisfies(r -> assertThat(r).containsEntry("status", "INACTIVE"));
    }

    @Test
    void anExistingTenantGetsItFromTheDailyRunUnlessItHasItsOwnRuleOnThePair() throws Exception {
        // provisioned before the seed: system roles current, no rule
        UUID existing = FIX.tenant("sod-sys-old");
        in(existing, systemRoles::syncSystemRoles);
        ADMIN.update("delete from core.sod_rule where tenant_id = ?", existing);
        assertThat(in(existing, systemRoles::syncIfTemplateOutdated)).isZero(); // no role changed
        assertThat(rules(existing)).singleElement().satisfies(r -> assertThat(r).containsEntry("code", CODE));

        // a tenant that made its own rule on the same pair: no duplicate
        UUID own = FIX.tenant("sod-sys-own");
        ADMIN.update("""
                insert into core.sod_rule (tenant_id, code, name, rule_type, permission_code_a, permission_code_b,
                                           enforcement)
                values (?, 'MY_PIT_RULE', 'Quy tắc riêng', 'SAME_ACTOR', 'pay.pit.declaration', 'pay.pit_sign.execute',
                        'BLOCK')""", own);
        in(own, systemRoles::syncSystemRoles);
        assertThat(rules(own)).singleElement().satisfies(r -> assertThat(r).containsEntry("code", "MY_PIT_RULE")
                .containsEntry("is_system", false));
    }
}

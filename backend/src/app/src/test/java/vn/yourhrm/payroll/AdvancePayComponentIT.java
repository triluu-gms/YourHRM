package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Decision PAY-P2-27 as {@code yhrm_app_pay}: the system component ADVANCE_PAY is seeded once per tenant with one
 * ACTIVE MANUAL version that is PIT-exempt and in no basis; its PIT / SI / trade-union flags cannot be changed through
 * the API (422 {@code component-flags-locked}) nor in SQL (trigger); a tenant-made ADVANCE_PAY is taken over only when
 * its versions already carry those flags.
 */
class AdvancePayComponentIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/components";

    @Autowired
    ComponentCatalogueService catalogue;

    TestUser admin(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID role = FIX.role(tenant, "PAY_ADMIN", false, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE);
        TestUser admin = FIX.user(tenant, "adv-comp-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return admin;
    }

    ResultActions version(TestUser u, UUID component, String flags) throws Exception {
        return mvc.perform(post(BASE + "/" + component + "/versions").with(as(u))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"validFrom":"2030-01-01","calcMethod":"MANUAL","flags":%s}""".formatted(flags)));
    }

    @Test
    void seededOnceWithLockedFlags() throws Exception {
        TestUser admin = admin("pay-advpay-seed");
        UUID id = SimulationIT.in(admin, () -> catalogue.ensureLockedSystemComponent("ADVANCE_PAY")).orElseThrow();
        UUID again = SimulationIT.in(admin, () -> catalogue.ensureLockedSystemComponent("ADVANCE_PAY"))
                .orElseThrow();
        assertThat(again).isEqualTo(id);

        Map<String, Object> c = ADMIN.queryForMap("""
                select code, name, name_en, component_type, is_system, status from pay.salary_component
                 where tenant_id = ? and id = ?""", admin.tenantId(), id);
        assertThat(c).containsEntry("component_type", "EARNING").containsEntry("is_system", true)
                .containsEntry("status", "ACTIVE").containsEntry("name", "Chi tạm ứng lương");
        List<Map<String, Object>> versions = ADMIN.queryForList("""
                select calc_method, pit_treatment, is_si_basis, is_tu_basis, is_prorated, status, valid_from::text,
                       valid_to from pay.component_version where tenant_id = ? and component_id = ?""",
                admin.tenantId(), id);
        assertThat(versions).hasSize(1);
        assertThat(versions.get(0)).containsEntry("calc_method", "MANUAL").containsEntry("pit_treatment", "EXEMPT")
                .containsEntry("is_si_basis", false).containsEntry("is_tu_basis", false)
                .containsEntry("is_prorated", false).containsEntry("status", "ACTIVE")
                .containsEntry("valid_from", "2000-01-01");
        assertThat(versions.get(0).get("valid_to")).isNull();

        // API: the locked flags cannot change, the others can
        version(admin, id, "{\"pitTreatment\":\"TAXABLE\"}").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("component-flags-locked"))
                .andExpect(jsonPath("$.flags[0]").value("pitTreatment"));
        version(admin, id, "{\"pitTreatment\":\"EXEMPT\",\"siBasis\":true,\"tuBasis\":true}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("component-flags-locked"))
                .andExpect(jsonPath("$.flags.length()").value(2));
        version(admin, id, "{\"pitTreatment\":\"EXEMPT\",\"severanceBasis\":false}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DRAFT"));

        // SQL backstop
        assertThatThrownBy(() -> ADMIN.update("""
                update pay.component_version set pit_treatment = 'TAXABLE'
                 where tenant_id = ? and component_id = ?""", admin.tenantId(), id))
                .hasMessageContaining("locked");
        assertThatThrownBy(() -> ADMIN.update("""
                update pay.component_version set is_si_basis = true
                 where tenant_id = ? and component_id = ?""", admin.tenantId(), id))
                .hasMessageContaining("locked");
    }

    @Test
    void tenantComponentTakenOverOnlyWithTheLockedFlags() throws Exception {
        TestUser admin = admin("pay-advpay-take");
        UUID own = ADMIN.queryForObject("""
                insert into pay.salary_component (tenant_id, code, name, component_type)
                values (?, 'ADVANCE_PAY', 'Tạm ứng', 'EARNING') returning id""", UUID.class, admin.tenantId());
        ADMIN.update("""
                insert into pay.component_version (tenant_id, component_id, valid_from, calc_method, status)
                values (?, ?, '2026-01-01', 'MANUAL', 'ACTIVE')""", admin.tenantId(), own);

        // a TAXABLE version: not taken over, not used for advances
        Optional<UUID> taken = SimulationIT.in(admin, () -> catalogue.ensureLockedSystemComponent("ADVANCE_PAY"));
        assertThat(taken).isEmpty();
        assertThat(ADMIN.queryForObject("select is_system from pay.salary_component where tenant_id = ? and id = ?",
                Boolean.class, admin.tenantId(), own)).isFalse();

        // the C&B retires it: taken over, the seeded version added
        ADMIN.update("update pay.component_version set status = 'RETIRED' where tenant_id = ? and component_id = ?",
                admin.tenantId(), own);
        taken = SimulationIT.in(admin, () -> catalogue.ensureLockedSystemComponent("ADVANCE_PAY"));
        assertThat(taken).contains(own);
        assertThat(ADMIN.queryForObject("select is_system from pay.salary_component where tenant_id = ? and id = ?",
                Boolean.class, admin.tenantId(), own)).isTrue();
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.component_version
                 where tenant_id = ? and component_id = ? and status = 'ACTIVE' and pit_treatment = 'EXEMPT'""",
                Integer.class, admin.tenantId(), own)).isEqualTo(1);
    }
}

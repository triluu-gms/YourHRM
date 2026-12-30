package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.lifecycle.RetentionJobService;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-082 retention job: the effective policy (tenant override over the global register), the cut-off from the
 * period, legal holds (category, subject), the NO_HANDLER gap report, dry run by default, apply only when enabled, and
 * only the bound tenant's records change.
 */
class RetentionJobIT extends IntegrationTest {

    @Autowired
    RetentionJobService retention;

    record World(UUID tenant, TestUser dpo) {
    }

    @BeforeEach
    void globalPolicies() {
        ADMIN.update("""
                insert into saas.retention_policy (tenant_id, data_category, retention_period, legal_floor, anchor_event,
                       action)
                values (sys.global_tenant_id(), 'PRIVACY_DSR_RECORD', interval '3 years', interval '1 year',
                        'RECORD_DATE', 'ANONYMISE'),
                       (sys.global_tenant_id(), 'HR_LABOUR_RECORD', interval '10 years', interval '10 years',
                        'EMPLOYMENT_END', 'ANONYMISE')
                on conflict (tenant_id, data_category) do nothing""");
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID role = FIX.role(tenant, "DPO", false, SaasPermissions.PRIVACY_VIEW, SaasPermissions.RETENTION_RUN,
                SaasPermissions.LEGAL_HOLD_UPDATE);
        TestUser dpo = FIX.user(tenant, "dpo-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(dpo, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return new World(tenant, dpo);
    }

    UUID closedDsr(UUID tenant, UUID subject, String closedAgo) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into saas.data_subject_request (tenant_id, id, subject_type, subject_id, request_type, received_at,
                       due_at, status, completed_at, description, decision_note)
                values (?, ?, 'PERSON', ?, 'ACCESS', now() - cast(? as interval) - interval '10 days',
                        now() - cast(? as interval), 'COMPLETED', now() - cast(? as interval), 'Tôi muốn xem hồ sơ',
                        'Đã gửi bản sao')""", tenant, id, subject, closedAgo, closedAgo, closedAgo);
        return id;
    }

    String description(UUID dsr) {
        return ADMIN.queryForObject("select description from saas.data_subject_request where id = ?", String.class,
                dsr);
    }

    @Test
    void dryRunReportsTheCategoriesAndApplyAnonymisesOnlyPastTheCutoffOutsideHolds() throws Exception {
        World w = world("ret-a");
        World other = world("ret-b");
        UUID held = Ids.newId();
        UUID old = closedDsr(w.tenant(), Ids.newId(), "4 years");
        UUID heldOld = closedDsr(w.tenant(), held, "4 years");
        UUID recent = closedDsr(w.tenant(), Ids.newId(), "1 year");
        UUID otherOld = closedDsr(other.tenant(), Ids.newId(), "4 years");
        mvc.perform(post("/api/v1/saas/privacy/legal-holds").with(as(w.dpo())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"SUBJECT\",\"subjectType\":\"PERSON\",\"subjectId\":\"" + held
                        + "\",\"reason\":\"Tranh chấp lao động\"}")).andExpect(status().isCreated());

        // dry run (default): counts, nothing changes
        mvc.perform(post("/api/v1/saas/privacy/retention-runs").with(as(w.dpo())).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.run.dryRun").value(true))
                .andExpect(jsonPath("$.run.status").value("COMPLETED"))
                .andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].outcome").value("DRY_RUN"))
                .andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].eligible").value(2))
                .andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].held").value(1))
                .andExpect(jsonPath("$.items[?(@.dataCategory == 'HR_LABOUR_RECORD')].outcome").value("NO_HANDLER"));
        assertThat(description(old)).isNotNull();

        // applying is off by default
        mvc.perform(post("/api/v1/saas/privacy/retention-runs").with(as(w.dpo())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"dryRun\":false}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("retention-apply-disabled"));

        ReflectionTestUtils.setField(retention, "applyEnabled", true);
        try {
            // D-dev2-12: the category itself must be switched on, otherwise it is only counted
            mvc.perform(post("/api/v1/saas/privacy/retention-runs").with(as(w.dpo()))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"dryRun\":false}")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].outcome")
                            .value("APPLY_DISABLED"))
                    .andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].eligible").value(2))
                    .andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].applied").value(0));
            assertThat(description(old)).isNotNull();
            // the legal publisher switches the category on in the back-office, with the PO + DPO decision as reason
            UUID publisher = UUID.randomUUID();
            mvc.perform(put("/api/v1/platform/privacy/retention-policies/PRIVACY_DSR_RECORD/apply")
                    .with(asOperator(publisher, PlatformOperator.LEGAL_PUBLISHER))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("reason-required"));
            mvc.perform(put("/api/v1/platform/privacy/retention-policies/PRIVACY_DSR_RECORD/apply")
                    .with(as(w.dpo())).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"enabled\":true,\"reason\":\"x\"}")).andExpect(status().is4xxClientError());
            mvc.perform(put("/api/v1/platform/privacy/retention-policies/PRIVACY_DSR_RECORD/apply")
                    .with(asOperator(publisher, PlatformOperator.LEGAL_PUBLISHER))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"enabled\":true,\"reason\":\"PO + DPO 2027-01: DSR records 1 year\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.applyEnabled").value(true));
            mvc.perform(get("/api/v1/platform/privacy/retention-policies")
                    .with(asOperator(publisher, PlatformOperator.LEGAL_PUBLISHER))).andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].applyEnabled").value(true));
            assertThat(ADMIN.queryForObject("""
                    select count(*) from saas.platform_audit_event where action = 'privacy.RetentionApplySet'
                       and actor_id = ? and detail->>'category' = 'PRIVACY_DSR_RECORD'""", Integer.class, publisher))
                    .isEqualTo(1);
            mvc.perform(post("/api/v1/saas/privacy/retention-runs").with(as(w.dpo()))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"dryRun\":false}")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].outcome")
                            .value("APPLIED"))
                    .andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].applied").value(1));
        } finally {
            ReflectionTestUtils.setField(retention, "applyEnabled", false);
            ADMIN.update("""
                    update saas.retention_policy set apply_enabled = false
                     where tenant_id = sys.global_tenant_id() and data_category = 'PRIVACY_DSR_RECORD'""");
        }
        assertThat(description(old)).isNull();
        assertThat(description(heldOld)).isNotNull();
        assertThat(description(recent)).isNotNull();
        assertThat(description(otherOld)).as("another tenant").isNotNull();

        mvc.perform(get("/api/v1/saas/privacy/retention-runs").with(as(w.dpo()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void aTenantOverrideAndACategoryHoldApply() throws Exception {
        World w = world("ret-c");
        UUID dsr = closedDsr(w.tenant(), Ids.newId(), "2 years");
        // tenant keeps DSR records 18 months only (above the 1-year floor): now past retention
        ADMIN.update("""
                insert into saas.retention_policy (tenant_id, data_category, retention_period, legal_floor, anchor_event,
                       action) values (?, 'PRIVACY_DSR_RECORD', interval '18 months', interval '1 year', 'RECORD_DATE',
                       'ANONYMISE')""", w.tenant());
        mvc.perform(post("/api/v1/saas/privacy/retention-runs").with(as(w.dpo())).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].eligible")
                .value(1));
        mvc.perform(post("/api/v1/saas/privacy/legal-holds").with(as(w.dpo())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"CATEGORY\",\"dataCategory\":\"PRIVACY_DSR_RECORD\",\"reason\":\"Thanh tra\"}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/saas/privacy/retention-runs").with(as(w.dpo())).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(jsonPath("$.items[?(@.dataCategory == 'PRIVACY_DSR_RECORD')].outcome")
                .value("HELD"));
        assertThat(description(dsr)).isNotNull();
        // the nightly pass runs every live tenant (dry run)
        assertThat(PlatformContext.call("test", retention::runAllTenants)).isPositive();
    }
}

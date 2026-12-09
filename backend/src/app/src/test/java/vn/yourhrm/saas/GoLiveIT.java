package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.onboarding.GoLiveReadiness;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceLoadGate;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * EP-SAAS-09 go-live: cut-over plan, load-order gate, reconciliation report with customer control totals, two-person
 * sign-off, readiness of the first regular run, lock on the first approved regular run and four-eyes adjustment
 * batches.
 */
class GoLiveIT extends IntegrationTest {

    private static final LocalDate G = LocalDate.of(2026, 7, 1);
    private static final String BASE = "/api/v1/saas/golive";

    @Autowired
    OpeningBalanceLoadGate gate;
    @Autowired
    GoLiveReadiness readiness;
    @Autowired
    List<BusConsumer> consumers;

    @Test
    void cutoverReconcileSignLockAndAdjust() throws Exception {
        BusConsumer lockConsumer = consumers.stream().filter(c -> c.name().equals("saas.OpeningBalanceLock"))
                .findFirst().orElseThrow();
        UUID tenant = FIX.tenant("golive");
        UUID le = FIX.legalEntity(tenant, "GL01");
        UUID role = FIX.role(tenant, "GOLIVE_ALL", false, SaasPermissions.GOLIVE_VIEW, SaasPermissions.GOLIVE_UPDATE,
                SaasPermissions.GOLIVE_SIGNOFF, SaasPermissions.GOLIVE_ADJUSTMENT_APPROVE);
        TestUser hr = FIX.user(tenant, "hr-" + tenant.toString().substring(24) + "@test.local");
        TestUser fin = FIX.user(tenant, "fin-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(hr, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(fin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        // catalogue lists the load order
        mvc.perform(get(BASE + "/catalogue").with(as(hr))).andExpect(status().isOk());

        // plan: go-live month G, balances as at the end of the previous month
        String plan = mvc.perform(post(BASE + "/plans").with(as(hr)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"legalEntityId":"%s","goLiveMonth":"%s",
                                 "skippedSteps":["SALARY_HISTORY","SI_HISTORY","LEAVE","LOAN"]}""".formatted(le, G)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cutoffDate").value("2026-06-30"))
                .andExpect(jsonPath("$.taxYearStart").value("2026-01-01"))
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andReturn().getResponse().getContentAsString();
        String planId = JsonPath.read(plan, "$.id");
        mvc.perform(post(BASE + "/plans").with(as(hr)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"legalEntityId\":\"%s\",\"goLiveMonth\":\"%s\"}".formatted(le, G)))
                .andExpect(status().isConflict());

        // gate: load order and as-of date
        assertThatThrownBy(() -> in(hr, () -> {
            gate.check("CREATE", le, "OB_EMPLOYEE_MASTER", G);
            return null;
        })).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("load-order"));
        FIX.orgUnit(tenant, "ROOT", null, le, FIX.location(tenant, le, "L1"), TestFixtures.EPOCH, null);
        in(hr, () -> {
            gate.check("CREATE", le, "OB_EMPLOYEE_MASTER", G);
            return null;
        });
        assertThatThrownBy(() -> in(hr, () -> {
            gate.check("CREATE", le, "OB_EMPLOYEE_MASTER", G.minusDays(1));
            return null;
        })).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("as-of-not-go-live"));
        assertThatThrownBy(() -> in(hr, () -> {
            gate.check("CREATE", le, "OB_YTD_PAYROLL", G);
            return null;
        })).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("load-order"));

        // employee master and YTD committed (as Core's engine would leave them)
        committedJob(tenant, le, "OB_EMPLOYEE_MASTER", "hr");
        UUID ytd = committedJob(tenant, le, "OB_YTD_PAYROLL", "pay");
        ADMIN.update("""
                insert into core.import_reconciliation (tenant_id, import_job_id, check_code, grain_key, control_value,
                       staged_value, committed_value, status)
                values (?, ?, 'YTD_GROSS', 'LE=GL01', 1000, 1000, 1000, 'MATCHED')""", tenant, ytd);

        mvc.perform(get(BASE + "/plans/" + planId + "/dashboard").with(as(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blockers.length()").value(0));

        // customer control total differs: one unexplained difference, tolerance 0
        mvc.perform(put(BASE + "/plans/" + planId + "/control-totals").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"source\":\"LEGACY_PAYROLL\",\"metric\":\"YTD_GROSS\",\"grainKey\":\"LE=GL01\","
                                + "\"value\":999}]"))
                .andExpect(status().isOk());
        String report = mvc.perform(get(BASE + "/plans/" + planId + "/reconciliation").with(as(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unexplainedCount").value(1))
                .andReturn().getResponse().getContentAsString();
        assertThat(report).contains("CUSTOMER_TOTAL");

        // a frozen run with an unexplained difference cannot be signed
        String run1 = JsonPath.read(freeze(hr, planId), "$.id");
        mvc.perform(post(BASE + "/plans/" + planId + "/reconciliation-runs/" + run1 + "/sign").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"HR\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("reconciliation-open"));

        // explain, freeze again, sign by two different people
        mvc.perform(post(BASE + "/plans/" + planId + "/reconciliation/explanations").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"CONTROL:YTD_GROSS\",\"grainKey\":\"LE=GL01\","
                                + "\"explanation\":\"Rounding in the legacy payroll\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unexplainedCount").value(0));
        String run2 = JsonPath.read(freeze(hr, planId), "$.id");
        assertThat(in(hr, () -> readiness.regularRunBlocker(le, G))).isPresent();
        sign(hr, planId, run2, "HR").andExpect(status().isOk());
        sign(hr, planId, run2, "FINANCE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("second-signer-required"));
        sign(fin, planId, run2, "FINANCE").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SIGNED"));

        // first regular run: months before G stay blocked, G is ready
        assertThat(in(hr, () -> readiness.regularRunBlocker(le, G.minusMonths(1)))).isPresent();
        assertThat(in(hr, () -> readiness.regularRunBlocker(le, G))).isEmpty();

        // adjustments need the lock
        String batchBody = """
                {"reason":"Late bonus in March","lines":[{"ledger":"YTD","employeeNo":"NV001","month":"2026-03-01",
                 "code":"GROSS","delta":150000}]}""";
        mvc.perform(post(BASE + "/plans/" + planId + "/adjustments").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON).content(batchBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("cutover-not-locked"));

        // the first approved regular run of G locks the plan (comparison runs and earlier months do not)
        in(hr, () -> {
            lockConsumer.handle(runEvent(tenant, le, "COMPARISON", "APPROVED", G));
            lockConsumer.handle(runEvent(tenant, le, "REGULAR", "SUBMITTED", G));
            return null;
        });
        mvc.perform(get(BASE + "/plans/" + planId).with(as(hr))).andExpect(jsonPath("$.status").value("OPEN"));
        in(hr, () -> {
            lockConsumer.handle(runEvent(tenant, le, "REGULAR", "APPROVED", G));
            return null;
        });
        mvc.perform(get(BASE + "/plans/" + planId).with(as(hr)))
                .andExpect(jsonPath("$.status").value("LOCKED"))
                .andExpect(jsonPath("$.lockedPeriodMonth").value(G.toString()));
        assertThatThrownBy(() -> in(hr, () -> {
            gate.check("CREATE", le, "OB_LOAN", G);
            return null;
        })).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("opening-balance-locked"));
        assertThatThrownBy(() -> ADMIN.update("delete from saas.golive_cutover where tenant_id = ? and id = ?::uuid",
                tenant, planId)).hasMessageContaining("is locked");

        // adjustment batch: requester cannot decide it
        String batch = mvc.perform(post(BASE + "/plans/" + planId + "/adjustments").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON).content(batchBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn().getResponse().getContentAsString();
        String batchId = JsonPath.read(batch, "$.id");
        mvc.perform(post(BASE + "/plans/" + planId + "/adjustments/" + batchId + "/submit").with(as(hr)))
                .andExpect(status().isOk());
        String decision = "{\"approve\":true,\"note\":\"ok\"}";
        mvc.perform(post(BASE + "/plans/" + planId + "/adjustments/" + batchId + "/decision").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON).content(decision))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("four-eyes"));
        mvc.perform(post(BASE + "/plans/" + planId + "/adjustments/" + batchId + "/decision").with(as(fin))
                        .contentType(MediaType.APPLICATION_JSON).content(decision))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
    }

    @Test
    void withoutPermissionForbidden() throws Exception {
        UUID tenant = FIX.tenant("golive-noperm");
        TestUser user = FIX.user(tenant, "nobody-" + tenant.toString().substring(24) + "@test.local");
        mvc.perform(get(BASE + "/plans").with(as(user))).andExpect(status().isForbidden());
    }

    private String freeze(TestUser u, String planId) throws Exception {
        return mvc.perform(post(BASE + "/plans/" + planId + "/reconciliation-runs").with(as(u)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
    }

    private org.springframework.test.web.servlet.ResultActions sign(TestUser u, String planId, String runId,
            String role) throws Exception {
        return mvc.perform(post(BASE + "/plans/" + planId + "/reconciliation-runs/" + runId + "/sign").with(as(u))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"" + role + "\"}"));
    }

    private static UUID committedJob(UUID tenant, UUID le, String type, String module) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into core.import_job (tenant_id, id, import_type, owner_module, mode, template_version,
                       legal_entity_id, as_of_date, status, signed_off_at, committed_at)
                values (?, ?, ?, ?, 'OPENING_BALANCE', '1', ?, ?, 'COMMITTED', now(), now())""",
                tenant, id, type, module, le, java.sql.Date.valueOf(G));
        return id;
    }

    private static BusEvent runEvent(UUID tenant, UUID le, String runType, String status, LocalDate month) {
        UUID runId = Ids.newId();
        String payload = """
                {"runId":"%s","runNo":"PR-1","legalEntityId":"%s","runType":"%s","status":"%s","periodMonth":"%s"}"""
                .formatted(runId, le, runType, status, month);
        return new BusEvent(Ids.newId(), "pay.PayrollRunStatusChanged", 1, "pay", tenant, le, "payroll_run", runId,
                Instant.now(), month, null, false, false, payload);
    }

    private static <T> T in(TestUser u, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(u.tenantId(), u.userId(), u.identityId().toString(), "t",
                "vi-VN"), call);
    }
}

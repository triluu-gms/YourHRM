package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs.AffectedRun;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs.Summary;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-026: a published legal pack that changes payroll keys marks calculated, not yet approved runs of the
 * changed periods stale and lists approved / paid / closed ones as retro candidates; other packs change nothing.
 */
class LegalPackJobIT extends IntegrationTest {

    @Autowired
    PayrollLegalPackJobs jobs;

    @Test
    void payrollRunsReachedByTheChangeAreStaleOrRetroCandidates() throws Exception {
        UUID tenant = FIX.tenant("pay-legal-pack");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID role = FIX.role(tenant, "PAY_PACK", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE);
        TestUser admin = FIX.user(tenant, "pack-admin-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID group = UUID.fromString(JsonPath.read(mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"code":"VP","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,"payDayMonthOffset":1,
                         "stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id"));

        UUID dec = RunFixtures.run(ADMIN, tenant, group, period(tenant, group, 2026, 12), le, "CLOSED");
        UUID jan = RunFixtures.run(ADMIN, tenant, group, period(tenant, group, 2027, 1), le, "PAID");
        UUID feb = RunFixtures.run(ADMIN, tenant, group, period(tenant, group, 2027, 2), le, "CALCULATED");

        Summary none = TenantContext.callWith(new TenantContext(tenant, null, null, "pack", null),
                () -> jobs.onLegalPackPublished(new LegalParameterPackPublished(2, 1, Set.of("LEAVE.ANNUAL_DAYS"),
                        List.of(LocalDate.of(2027, 1, 1)))));
        assertThat(none.relevantKeys()).isEmpty();
        assertThat(none.staleRuns()).isEmpty();

        Summary s = TenantContext.callWith(new TenantContext(tenant, null, null, "pack", null),
                () -> jobs.onLegalPackPublished(new LegalParameterPackPublished(2, 1,
                        Set.of("PIT.BRACKETS", "LEAVE.ANNUAL_DAYS"), List.of(LocalDate.of(2027, 1, 1)))));
        assertThat(s.relevantKeys()).containsExactly("PIT.BRACKETS");
        assertThat(s.changedFrom()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(s.staleRuns()).extracting(AffectedRun::runId).containsExactly(feb);
        // December ended before the change: not affected
        assertThat(s.retroCandidates()).extracting(AffectedRun::runId).containsExactly(jan).doesNotContain(dec);
        assertThat(ADMIN.queryForObject("select stale_reason from pay.payroll_run where tenant_id = ? and id = ?",
                String.class, tenant, feb)).isEqualTo("LEGAL_PACK");

        // runs calculated with the new pack are not touched
        Summary again = TenantContext.callWith(new TenantContext(tenant, null, null, "pack", null),
                () -> jobs.onLegalPackPublished(new LegalParameterPackPublished(1, 0, Set.of("PIT.BRACKETS"),
                        List.of(LocalDate.of(2026, 1, 1)))));
        assertThat(again.staleRuns()).isEmpty();
        assertThat(again.retroCandidates()).isEmpty();

        // a tenant override set (version 1) changes values like a pack: runs calculated with override version 0
        PayrollLegalPackJobs.OverrideSummary o = TenantContext.callWith(new TenantContext(tenant, null, null, "ovr",
                null), () -> jobs.onOverridesActivated(new PayrollLegalPackJobs.OverridesActivated(1,
                        Set.of("PIT.BRACKETS"), LocalDate.of(2027, 1, 1), true, Set.of())));
        assertThat(o.staleRuns()).extracting(AffectedRun::runId).containsExactly(feb);
        assertThat(o.retroCandidates()).extracting(AffectedRun::runId).containsExactly(jan);
        assertThat(TenantContext.callWith(new TenantContext(tenant, null, null, "ovr", null),
                () -> jobs.onOverridesActivated(new PayrollLegalPackJobs.OverridesActivated(1,
                        Set.of("LEAVE.ANNUAL_DAYS"), null, true, Set.of()))).relevantKeys()).isEmpty();
        // a legal-entity override of ANOTHER legal entity leaves this one's runs alone
        PayrollLegalPackJobs.OverrideSummary other = TenantContext.callWith(new TenantContext(tenant, null, null,
                "ovr", null), () -> jobs.onOverridesActivated(new PayrollLegalPackJobs.OverridesActivated(2,
                        Set.of("PIT.BRACKETS"), LocalDate.of(2027, 1, 1), false, Set.of(UUID.randomUUID()))));
        assertThat(other.staleRuns()).isEmpty();
        assertThat(other.retroCandidates()).isEmpty();
        PayrollLegalPackJobs.OverrideSummary mine = TenantContext.callWith(new TenantContext(tenant, null, null,
                "ovr", null), () -> jobs.onOverridesActivated(new PayrollLegalPackJobs.OverridesActivated(2,
                        Set.of("PIT.BRACKETS"), LocalDate.of(2027, 1, 1), false, Set.of(le))));
        assertThat(mine.retroCandidates()).extracting(AffectedRun::runId).containsExactly(jan);
    }

    UUID period(UUID tenant, UUID group, int year, int month) {
        LocalDate start = LocalDate.of(year, month, 1);
        return RunFixtures.period(ADMIN, tenant, group, start, start.withDayOfMonth(start.lengthOfMonth()));
    }
}

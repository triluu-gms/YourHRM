package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import vn.yourhrm.payroll.PayslipWorld.World;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.jobs.PayrollPeriodicJobs;
import vn.yourhrm.payroll.internal.application.jobs.PayrollPeriodicJobs.JobRun;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.TestEntitlements;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Publication of payslips on ESS (US-PAY-094, BR-PAY-101/104): nothing is visible before the configured time; the
 * publication job publishes the due payslips of approved runs, notifies the employee in-app and marks for printing the
 * employees nobody can notify; the employee sees their own history, content and PDF (SELF scope), nobody else's.
 */
class PayslipPublishIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String BASE = "/api/v1/payroll/payslips";

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    PayrollPeriodicJobs periodic;

    static UUID slip(UUID run, UUID employment) {
        return ADMIN.queryForObject("""
                select id from pay.payslip where run_id = ? and employment_id = ? and status in ('PENDING','PUBLISHED')""",
                UUID.class, run, employment);
    }

    @Test
    void dueSlipsArePublishedNotifiedAndShownToTheEmployeeOnly() throws Exception {
        World w = PayslipWorld.world(mvc, events, ADMIN, FIX, "pay-slip-publish", 2);
        TestUser selfA = PPL.userWith(w.tenant(), "SELF", List.of(), PayrollPermissions.PAYSLIP_SELF,
                PayrollPermissions.PAYSLIP_VIEW);
        PPL.link(selfA, new PeopleFixtures.Employee(w.person(), w.employment(), null));
        TestUser selfB = PPL.userWith(w.tenant(), "SELF", List.of(), PayrollPermissions.PAYSLIP_SELF,
                PayrollPermissions.PAYSLIP_VIEW);
        UUID run = PayslipWorld.approvedRun(mvc, ADMIN, w);
        PayslipWorld.template(mvc, w.pay(), "PAY_PAYSLIP");
        UUID a = slip(run, w.employment());
        UUID b = slip(run, w.employments().get(1));

        // pending: not on ESS
        mvc.perform(get(BASE + "/ess").param("employmentId", w.employment().toString()).with(as(selfA)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(BASE + "/ess/" + a).with(as(selfA))).andExpect(status().isNotFound());

        // the job before the publication time publishes nothing; only tenant-wide senders may run it
        mvc.perform(post(BASE + "/publish-due").param("at", "2027-02-05T00:59:00Z").with(as(w.pay())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.published").value(0));
        mvc.perform(post(BASE + "/publish-due").with(as(w.otherLe()))).andExpect(status().isForbidden());
        // at 08:00 Vietnam time on the pay date
        mvc.perform(post(BASE + "/publish-due").param("at", "2027-02-05T01:00:00Z").with(as(w.pay())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.published").value(2))
                .andExpect(jsonPath("$.needsPrint").value(1)).andExpect(jsonPath("$.failures").value(0));
        assertThat(ADMIN.queryForObject("select status || ':' || needs_print || ':' || (document_id is not null)"
                + " from pay.payslip where id = ?", String.class, a)).isEqualTo("PUBLISHED:false:true");
        // B has no user account: nobody to notify, to be printed (R3-05)
        assertThat(ADMIN.queryForObject("select needs_print from pay.payslip where id = ?", Boolean.class, b))
                .isTrue();
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where recipient_user_id = ? and event_code = 'pay.PayslipPublished'
                   and deep_link = ?""", Integer.class, selfA.userId(), "/ess/payroll/payslips/" + a)).isOne();
        // running it again changes nothing
        mvc.perform(post(BASE + "/publish-due").param("at", "2027-02-06T01:00:00Z").with(as(w.pay())))
                .andExpect(jsonPath("$.published").value(0));

        // ESS: own history, content (first view recorded), PDF; nobody else's
        mvc.perform(get(BASE + "/ess").param("employmentId", w.employment().toString()).with(as(selfA)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(a.toString()))
                .andExpect(jsonPath("$[0].status").value("PUBLISHED"));
        mvc.perform(get(BASE + "/ess/" + a).with(as(selfA))).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.totals.net").value(17460000))
                .andExpect(jsonPath("$.content.sections[0].nameVi").value("Thu nhập"));
        assertThat(ADMIN.queryForObject("select first_viewed_at is not null from pay.payslip where id = ?",
                Boolean.class, a)).isTrue();
        mvc.perform(get(BASE + "/ess/" + a + "/pdf").with(as(selfA))).andExpect(status().isOk())
                .andExpect(jsonPath("$.url").isNotEmpty());
        mvc.perform(get(BASE + "/ess/" + b).with(as(selfA))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/ess/" + a).with(as(selfB))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/ess/" + a + "/pdf").with(as(selfB))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/ess").param("employmentId", w.employment().toString()).with(as(selfB)))
                .andExpect(status().isNotFound());
        // C&B without SELF: the ESS pages are not theirs
        mvc.perform(get(BASE + "/ess").param("employmentId", w.employment().toString()).with(as(w.pay())))
                .andExpect(status().isForbidden());
    }

    /**
     * The hourly publication job (BR-PAY-101, review X4) in a tenant context without a user, as the scheduler runs it:
     * nothing due = no report; the due payslips are published once with a PAYSLIP_PUBLISH report; a second run
     * publishes and reports nothing (idempotent).
     */
    @Test
    void theScheduledJobPublishesOnceAndReports() throws Exception {
        World w = PayslipWorld.world(mvc, events, ADMIN, FIX, "pay-slip-job", 2);
        // employee A has an ESS user to notify; employee B has none, so B's payslip is flagged for printing
        TestUser selfA = PPL.userWith(w.tenant(), "SELF", List.of(), PayrollPermissions.PAYSLIP_SELF,
                PayrollPermissions.PAYSLIP_VIEW);
        PPL.link(selfA, new PeopleFixtures.Employee(w.person(), w.employment(), null));
        UUID run = PayslipWorld.approvedRun(mvc, ADMIN, w);
        PayslipWorld.template(mvc, w.pay(), "PAY_PAYSLIP");
        UUID a = slip(run, w.employment());

        JobRun early = scheduled(w.tenant(), Instant.parse("2027-02-05T00:59:00Z"));
        assertThat(early.id()).isNull();
        assertThat(reports(w.tenant())).isZero();

        // payroll of the legal entity ended (read-only): no new work, the payslips stay PENDING (BR-SAAS-010)
        TestEntitlements.set(w.tenant(), "module.pay", w.le(), Access.READ_ONLY);
        assertThat(scheduled(w.tenant(), Instant.parse("2027-02-05T01:00:00Z")).id()).isNull();
        assertThat(ADMIN.queryForObject("select status from pay.payslip where id = ?", String.class, a))
                .isEqualTo("PENDING");
        TestEntitlements.set(w.tenant(), "module.pay", w.le(), Access.ENABLED);

        JobRun due = scheduled(w.tenant(), Instant.parse("2027-02-05T01:00:00Z"));
        assertThat(due.id()).isNotNull();
        assertThat(due.outcome()).isEqualTo("OK");
        assertThat(due.step().count()).isEqualTo(2);
        assertThat(due.step().items().getFirst()).containsEntry("published", 2).containsEntry("needsPrint", 1);
        assertThat(ADMIN.queryForObject("select status from pay.payslip where id = ?", String.class, a))
                .isEqualTo("PUBLISHED");
        assertThat(ADMIN.queryForObject("""
                select trigger_type || ':' || outcome || ':' || run_on || ':' || (created_by is null)
                  from pay.job_report where tenant_id = ? and job_code = 'PAYSLIP_PUBLISH'""", String.class,
                w.tenant())).isEqualTo("SCHEDULED:OK:2027-02-05:true");

        JobRun again = scheduled(w.tenant(), Instant.parse("2027-02-05T02:00:00Z"));
        assertThat(again.id()).isNull();
        assertThat(reports(w.tenant())).isOne();
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where event_code = 'pay.PayslipPublished' and deep_link = ?""",
                Integer.class, "/ess/payroll/payslips/" + a)).isOne();
    }

    JobRun scheduled(UUID tenant, Instant at) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "pay-payslip-job", null, null),
                () -> periodic.publishPayslips(at));
    }

    static int reports(UUID tenant) {
        return ADMIN.queryForObject("select count(*) from pay.job_report where tenant_id = ? and job_code = ?",
                Integer.class, tenant, PayrollPeriodicJobs.PAYSLIP_PUBLISH);
    }
}

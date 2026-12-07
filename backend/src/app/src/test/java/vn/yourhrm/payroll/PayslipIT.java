package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import vn.yourhrm.payroll.PayslipWorld.World;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;

/**
 * Payslips of approved runs (US-PAY-093, BR-PAY-100): issued PENDING when the run is approved with the frozen bilingual
 * content (sections, insurance, PIT, net, year to date, loan balance as of the approval), rendered to PDF from the pay
 * group's template in Core's document service, re-issued idempotently; C&amp;B of another legal entity sees nothing.
 */
class PayslipIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/payslips";

    @Autowired
    ApplicationEventPublisher events;

    static Map<String, Object> payslip(UUID run, UUID employment) {
        return ADMIN.queryForMap("""
                select id, status, template_code, publish_at, document_id, content::text as content, content_sha256
                  from pay.payslip where run_id = ? and employment_id = ? and status in ('PENDING', 'PUBLISHED')""",
                run, employment);
    }

    @Test
    void approvedRunsGetBilingualPayslipsRenderedFromTheTemplate() throws Exception {
        World w = PayslipWorld.world(mvc, events, ADMIN, FIX, "pay-slip-issue", 2);
        // a loan disbursed before the approval: its balance is on the payslip (US-PAY-090)
        UUID loan = Ids.newId();
        ADMIN.update("""
                insert into pay.loan (tenant_id, id, employment_id, legal_entity_id, loan_no, loan_type,
                       principal_amount, outstanding_amount, installment_count, start_month, status)
                values (?, ?, ?, ?, 'LN-SLIP-1', 'LOAN', 6000000, 5000000, 6, '2027-03-01', 'ACTIVE')""",
                w.tenant(), loan, w.employment(), w.le());
        ADMIN.update("""
                insert into pay.loan_transaction (tenant_id, loan_id, txn_type, txn_date, amount, outstanding_after,
                       created_at)
                values (?, ?, 'DISBURSEMENT', '2026-12-20', 6000000, 6000000, now() - interval '2 days'),
                       (?, ?, 'REPAYMENT', '2026-12-28', 1000000, 5000000, now() - interval '1 day')""",
                w.tenant(), loan, w.tenant(), loan);

        UUID run = PayslipWorld.approvedRun(mvc, ADMIN, w);
        assertThat(PayrollRunIT.runStatus(run)).isEqualTo("APPROVED");

        // issued after the approval: PENDING, default template, publication on the pay date (08:00 Vietnam time)
        Map<String, Object> slip = payslip(run, w.employment());
        assertThat(slip.get("status")).isEqualTo("PENDING");
        assertThat(slip.get("template_code")).isEqualTo("PAY_PAYSLIP");
        assertThat(slip.get("document_id")).isNull();
        assertThat(ADMIN.queryForObject("""
                select to_char(publish_at at time zone 'Asia/Ho_Chi_Minh', 'YYYY-MM-DD HH24:MI') from pay.payslip
                 where id = ?""", String.class, slip.get("id"))).isEqualTo("2027-02-05 08:00");
        assertThat(ADMIN.queryForObject("select count(*) from pay.payslip where run_id = ?", Integer.class, run))
                .isEqualTo(2);
        // the content is write-once for the application role
        assertThat(ADMIN.queryForObject("""
                select has_column_privilege('yhrm_app_pay', 'pay.payslip', 'content', 'UPDATE')::text || ','
                       || has_column_privilege('yhrm_app_pay', 'pay.payslip', 'status', 'UPDATE')::text""",
                String.class)).isEqualTo("false,true");

        UUID id = (UUID) slip.get("id");
        mvc.perform(get(BASE).param("runId", run.toString()).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].content").doesNotExist())
                // FE-BUG-018: lists carry the gross and net without the content
                .andExpect(jsonPath("$[?(@.id=='" + id + "')].grossAmount").value(20000000.0))
                .andExpect(jsonPath("$[?(@.id=='" + id + "')].netAmount").value(17460000.0));
        mvc.perform(get(BASE + "/" + id).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.payDate").value("2027-02-05"))
                .andExpect(jsonPath("$.content.format").value("pay.payslip/1"))
                .andExpect(jsonPath("$.content.header.paidDays").value(26))
                .andExpect(jsonPath("$.content.sections[0].code").value("EARNINGS"))
                .andExpect(jsonPath("$.content.sections[0].nameEn").value("Earnings"))
                .andExpect(jsonPath("$.content.sections[0].lines[0].code").value("BASE_SALARY"))
                // FE-BUG-019: the payslip line carries the component's name, not its code
                .andExpect(jsonPath("$.content.sections[0].lines[0].nameVi").value("Lương cơ bản theo ngày công"))
                .andExpect(jsonPath("$.content.sections[?(@.code=='INSURANCE')].total").value(2100000.0))
                .andExpect(jsonPath("$.content.sections[?(@.code=='PIT')].total").value(440000.0))
                .andExpect(jsonPath("$.content.totals.gross").value(20000000))
                .andExpect(jsonPath("$.content.totals.insurance").value(2100000))
                .andExpect(jsonPath("$.content.totals.net").value(17460000))
                .andExpect(jsonPath("$.content.ytd.taxYear").value(2027))
                .andExpect(jsonPath("$.content.ytd.gross").value(20000000))
                .andExpect(jsonPath("$.content.ytd.net").value(17460000))
                .andExpect(jsonPath("$.content.loans[0].loanNo").value("LN-SLIP-1"))
                .andExpect(jsonPath("$.content.loans[0].outstanding").value(5000000))
                .andExpect(jsonPath("$.content.loanOutstanding").value(5000000));
        mvc.perform(get(BASE + "/" + id + "/pdf").with(as(w.pay()))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payslip-pdf-missing"));

        // other legal entity: not found
        mvc.perform(get(BASE + "/" + id).with(as(w.otherLe()))).andExpect(status().isNotFound());
        mvc.perform(get(BASE).param("runId", run.toString()).with(as(w.otherLe()))).andExpect(status().isNotFound());
        mvc.perform(post(BASE + "/runs/" + run + "/issue").with(as(w.otherLe()))).andExpect(status().isNotFound());

        // without a template the PDF cannot be rendered; with it, issuing again keeps the payslips and renders them
        mvc.perform(post(BASE + "/runs/" + run + "/issue").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.issued").value(0)).andExpect(jsonPath("$.kept").value(2))
                .andExpect(jsonPath("$.pdfFailed").value(2));
        PayslipWorld.template(mvc, w.pay(), "PAY_PAYSLIP");
        mvc.perform(post(BASE + "/runs/" + run + "/issue").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.kept").value(2)).andExpect(jsonPath("$.pdfGenerated").value(2))
                .andExpect(jsonPath("$.pdfFailed").value(0));
        assertThat(payslip(run, w.employment()).get("content_sha256")).isEqualTo(slip.get("content_sha256"));
        mvc.perform(get(BASE + "/" + id + "/pdf").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.url").isNotEmpty());
        assertThat(ADMIN.queryForObject("""
                select d.document_type_code || ':' || d.owner_entity_type from core.document d
                  join pay.payslip s on s.document_id = d.id where s.id = ?""", String.class, id))
                .isEqualTo("PAY_PAYSLIP:pay.payslip");
        // a pay group may choose another payslip template (unknown codes fall back to the default)
        assertThat(vn.yourhrm.payroll.internal.application.payslip.PayslipDocuments.template("PAY_PAYSLIP_3"))
                .isEqualTo("PAY_PAYSLIP_3");
        assertThat(vn.yourhrm.payroll.internal.application.payslip.PayslipDocuments.template("CUSTOM"))
                .isEqualTo("PAY_PAYSLIP");
    }

    @Test
    void anUnlockedAndReApprovedRunSupersedesItsPayslips() throws Exception {
        World w = PayslipWorld.world(mvc, events, ADMIN, FIX, "pay-slip-unlock", 1);
        UUID run = PayslipWorld.approvedRun(mvc, ADMIN, w);
        UUID first = (UUID) payslip(run, w.employment()).get("id");
        // published already (as by the publication of US-PAY-094)
        ADMIN.update("update pay.payslip set status = 'PUBLISHED', published_at = now() where id = ?", first);

        mvc.perform(post(PayslipWorld.RUNS + "/" + run + "/unlock-requests").with(as(w.pay()))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"wrong OT\"}"))
                .andExpect(status().isCreated());
        UUID request = ADMIN.queryForObject("select id from pay.run_unlock_request where run_id = ?", UUID.class, run);
        PayslipWorld.decide(mvc, ADMIN, w.owner(), request, "APPROVE");
        assertThat(PayrollRunIT.runStatus(run)).isEqualTo("UNLOCKED");
        assertThat(ADMIN.queryForObject("select status from pay.payslip where id = ?", String.class, first))
                .isEqualTo("PUBLISHED");

        PayslipWorld.calculateSubmitApprove(mvc, ADMIN, w, run);
        Map<String, Object> second = payslip(run, w.employment());
        assertThat(second.get("id")).isNotEqualTo(first);
        assertThat(ADMIN.queryForObject("select status from pay.payslip where id = ?", String.class, first))
                .isEqualTo("SUPERSEDED");
        assertThat(ADMIN.queryForObject("select supersedes_payslip_id from pay.payslip where id = ?", UUID.class,
                second.get("id"))).isEqualTo(first);
    }
}

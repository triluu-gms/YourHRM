package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.people.api.SeparationEvents.TerminationScheduled;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestEntitlements;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * The final settlement of a leaver (US-PAY-087, decision P14-04): People's {@code TerminationScheduled} opens it with
 * the 14-working-day deadline clock [verify-legal]; manual items are added; the FINAL_SETTLEMENT run pays the prorated
 * salary, the notice compensation and the items with PIT, holds the attendance on submit, is approved and paid like a
 * regular run; the settlement follows the run, each change published as {@code pay.FinalSettlementStatusChanged}; the
 * statement is generated in Vietnamese and English.
 */
class FinalSettlementIT extends RunWorldSupport {

    static final LocalDate FEB1 = LocalDate.of(2027, 2, 1);
    static final LocalDate FEB15 = LocalDate.of(2027, 2, 15);
    static final String FS = "/api/v1/payroll/final-settlements";

    /** Publishes a tenant template of the statement (HTML) in Core. */
    void template(TestUser u, String code) throws Exception {
        String t = postJson(u, "/api/v1/core/document-templates", "{\"code\":\"" + code + "\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID template = UUID.fromString(com.jayway.jsonpath.JsonPath.read(t, "$.id"));
        String html = """
                <html><body><h1>QUYẾT TOÁN / FINAL SETTLEMENT</h1>
                <p>{{employee.no}} {{employee.name}} {{settlement.termination_date}} {{settlement.deadline_date}}</p>
                <pre>{{settlement.items}}</pre><p>{{settlement.earnings}} {{settlement.deductions}}</p></body></html>""";
        String uploaded = mvc.perform(multipart("/api/v1/core/document-templates/" + template + "/versions")
                        .file(new MockMultipartFile("file", "fs.html", "text/html", html.getBytes(StandardCharsets.UTF_8)))
                        .param("validFrom", "2025-01-01").with(as(u)))
                .andReturn().getResponse().getContentAsString();
        UUID version = UUID.fromString(com.jayway.jsonpath.JsonPath.read(uploaded, "$.versions[0].id"));
        postJson(u, "/api/v1/core/document-templates/" + template + "/versions/" + version + "/publish", "")
                .andExpect(status().isOk());
    }

    @Test
    void noSettlementIsOpenedWherePayrollIsNotEntitled() throws Exception {
        World w = world("pay-final-settlement-off");
        Emp a = w.emp();
        // BR-SAAS-008: payroll ended for this legal entity (its data read-only): no new settlement case
        TestEntitlements.set(w.tenant(), "module.pay", w.le(), Access.READ_ONLY);
        in(w.pay(), () -> events.publishEvent(new TerminationScheduled(w.tenant(), w.le(), a.person(),
                a.employment(), FEB15, Ids.newId(), Ids.newId(), "QD-02", "TERMINATION_BY_EMPLOYER", "EMPLOYER",
                "ART36", "REDUNDANCY", null, LocalDate.of(2027, 1, 15), FEB15, FEB15, 30, "CALENDAR", 3, List.of(),
                false, FEB15, null, "SEVERANCE", "ELIGIBLE", false, false)));
        mvc.perform(get(FS).with(as(w.pay()))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void aLeaverIsSettledByTheFinalSettlementRun() throws Exception {
        World w = world("pay-final-settlement");
        Emp a = w.emp();
        TestLegalParameters.define(w.tenant(), PayrollLegalKeys.FINAL_SETTLEMENT_DEADLINE_WORKING_DAYS,
                new BigDecimal("14"));

        UUID separation = Ids.newId();
        in(w.pay(), () -> events.publishEvent(new TerminationScheduled(w.tenant(), w.le(), a.person(),
                a.employment(), FEB15, separation, Ids.newId(), "QD-01", "TERMINATION_BY_EMPLOYER", "EMPLOYER",
                "ART36", "REDUNDANCY", null, LocalDate.of(2027, 1, 15), FEB15, FEB15, 30, "CALENDAR", 3, List.of(),
                false, FEB15, null, "SEVERANCE", "ELIGIBLE", false, false)));
        String list = mvc.perform(get(FS).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("OPEN"))
                .andExpect(jsonPath("$[0].deadlineDate").value("2027-03-05"))
                .andExpect(jsonPath("$[0].noticeShortfallDays").value(3))
                .andExpect(jsonPath("$[0].initiatedBy").value("EMPLOYER"))
                .andReturn().getResponse().getContentAsString();
        UUID fs = UUID.fromString(com.jayway.jsonpath.JsonPath.read(list, "$[0].id"));
        mvc.perform(get(FS + "/" + fs).with(as(w.other()))).andExpect(status().isNotFound());
        postJson(w.pay(), FS, "{\"employmentId\":\"" + a.employment() + "\",\"terminationDate\":\"2027-02-15\"}")
                .andExpect(status().isConflict());

        // manual items
        send(w.pay(), put(FS + "/" + fs + "/items"), """
                {"items":[{"code":"BONUS_X","amount":1}]}""").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("settlement-item-unknown"));
        send(w.pay(), put(FS + "/" + fs + "/items"), """
                {"items":[{"code":"training_refund","amount":1000000,"note":"Khóa học AWS"}]}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].code").value("TRAINING_REFUND"));

        // the employment ends; February attendance closed (11 worked days to the 15th)
        in(w.pay(), () -> events.publishEvent(new EmployeeTerminated(w.tenant(), w.le(), a.person(), a.employment(),
                FEB15, separation, Ids.newId(), "TERMINATION_BY_EMPLOYER", "ART36", "REDUNDANCY", FEB15, FEB15, 3,
                "SEVERANCE", "ELIGIBLE", List.of(), FEB15, true, false)));
        closeAttendance(w, FEB1, 11, null);

        UUID run = id(postJson(w.pay(), BASE, """
                {"payGroupId":"%s","payPeriodId":"%s","runType":"FINAL_SETTLEMENT","finalSettlementId":"%s"}"""
                .formatted(w.group(), period(w, FEB1), fs)).andExpect(status().isCreated()));
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"))
                .andExpect(jsonPath("$.totals.headcount").value(1));
        // notice compensation: 3 days x 20,000,000 / 26 [verify-legal]
        mvc.perform(get(BASE + "/" + run + "/employees/" + a.employment()).with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[?(@.componentCode=='NOTICE_PAY')].amount").value(2307692.0))
                .andExpect(jsonPath("$.lines[?(@.componentCode=='NOTICE_PAY')].detail").value("SETTLEMENT:NOTICE"))
                .andExpect(jsonPath("$.lines[?(@.componentCode=='TRAINING_REFUND')].amount").value(1000000.0))
                .andExpect(jsonPath("$.lines[?(@.componentCode=='TRAINING_REFUND')].kind").value("DEDUCTION"));
        mvc.perform(get(FS + "/" + fs).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CALCULATED"))
                .andExpect(jsonPath("$.runId").value(run.toString()))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[?(@.code=='NOTICE_PAY')].source").value("NOTICE"));
        // the PIT of the run includes the notice compensation
        assertThat(ADMIN.queryForObject("select gross_taxable_amount from pay.pit_withholding where run_id = ?",
                BigDecimal.class, run)).isGreaterThan(new BigDecimal("2307692"));

        // submit holds the attendance; approved and paid like a regular run
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk());
        assertThat(PayrollRunIT.holdStatus(run)).isEqualTo("ACTIVE");
        decide(w.hr(), run);
        decide(w.owner(), run);
        mvc.perform(get(FS + "/" + fs).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        send(w.pay(), put(FS + "/" + fs + "/items"), "{\"items\":[]}").andExpect(status().isConflict());
        postJson(w.pay(), BASE + "/" + run + "/paid", "{\"paidOn\":\"2027-02-28\"}").andExpect(status().isOk());
        mvc.perform(get(FS + "/" + fs).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.overdue").value(false));
        assertThat(ADMIN.queryForList("""
                select payload ->> 'status' from pay.outbox_event
                 where aggregate_id = ? and event_type = 'pay.FinalSettlementStatusChanged' order by created_at, id""",
                String.class, fs)).containsExactly("OPEN", "CALCULATED", "APPROVED", "PAID");

        // the statement in both languages
        template(w.hr(), "PAY_FINAL_SETTLEMENT_VI");
        template(w.hr(), "PAY_FINAL_SETTLEMENT_EN");
        postJson(w.pay(), FS + "/" + fs + "/statement", "{\"language\":\"fr\"}")
                .andExpect(status().isUnprocessableContent());
        postJson(w.pay(), FS + "/" + fs + "/statement", "{\"language\":\"en\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.statementLanguage").value("en"))
                .andExpect(jsonPath("$.statementDocumentId").isNotEmpty());
        postJson(w.pay(), FS + "/" + fs + "/statement", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.statementLanguage").value("vi"));
    }
}

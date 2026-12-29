package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * SI liabilities (BR-PAY-049, Payroll P2 Dev3): the month's payable from the SI history against the payments recorded,
 * outstanding and estimated interest; a cancelled payment no longer counts; an employee arrear recovered in two steps
 * and another waived.
 */
class SiDebtIT extends IntegrationTest {

    static final PayP2Dev3Fixtures F = new PayP2Dev3Fixtures(ADMIN, FIX);

    @Autowired
    ApplicationEventPublisher events;

    @Test
    void reportPaymentsAndArrears() throws Exception {
        var c = F.setup("pay-si-debt", PayrollPermissions.SI_DEBT_VIEW, PayrollPermissions.SI_DEBT_UPDATE);
        TestLegalParameters.define(c.tenant(), "SI.LATE_PAYMENT.DAILY_RATE", new BigDecimal("0.0003"));
        Employee a = F.hire(c, events, "Lê", "An", "A", LocalDate.of(2026, 1, 1), "10000000");
        LocalDate oct = LocalDate.of(2026, 10, 1);
        LocalDate nov = LocalDate.of(2026, 11, 1);
        // October: SI 800,000 + 1,700,000, HI 150,000 + 300,000 = 2,950,000; November: SI 2,500,000
        F.siOpening(c, a, oct, "SI", "10000000", "0.08", "0.17");
        F.siOpening(c, a, oct, "HI", "10000000", "0.015", "0.03");
        F.siOpening(c, a, nov, "SI", "10000000", "0.08", "0.17");
        TestUser u = c.admin();

        mvc.perform(post("/api/v1/payroll/si-debts/payments").with(as(u)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"legalEntityId":"%s","contributionMonth":"2026-10-01","paidOn":"2026-11-25",
                                 "amount":2950000,"reference":"UNC-01"}""".formatted(c.le())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        String wrong = mvc.perform(post("/api/v1/payroll/si-debts/payments").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalEntityId":"%s","contributionMonth":"2026-11-01","amount":2000000}"""
                                .formatted(c.le())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID wrongId = UUID.fromString(JsonPath.read(wrong, "$.id"));
        mvc.perform(post("/api/v1/payroll/si-debts/payments/" + wrongId + "/cancel").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Nhập nhầm\",\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(post("/api/v1/payroll/si-debts/payments").with(as(u)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"legalEntityId":"%s","contributionMonth":"2026-11-01","paidOn":"2026-12-20",
                                 "amount":1500000}""".formatted(c.le())))
                .andExpect(status().isOk());

        // employee arrear of November: 300,000 recovered 100,000 + 200,000; another one waived
        String debt = mvc.perform(post("/api/v1/payroll/si-debts/employees").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"employmentId":"%s","originMonth":"2026-11-01","owedAmount":300000}"""
                                .formatted(a.employmentId())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.source").value("MANUAL"))
                .andReturn().getResponse().getContentAsString();
        UUID debtId = UUID.fromString(JsonPath.read(debt, "$.id"));
        mvc.perform(post("/api/v1/payroll/si-debts/employees/" + debtId + "/recover").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":100000,\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.remaining").value(200000));
        mvc.perform(post("/api/v1/payroll/si-debts/employees/" + debtId + "/recover").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":250000,\"version\":1}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("si-debt-over-recovery"));
        mvc.perform(get("/api/v1/payroll/si-debts/report").param("legalEntityId", c.le().toString())
                        .param("fromMonth", "2026-10-01").param("toMonth", "2026-12-01").param("asOf", "2027-01-20")
                        .with(as(u)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.months.length()").value(3))
                .andExpect(jsonPath("$.months[0].payable").value(2950000))
                .andExpect(jsonPath("$.months[0].status").value("PAID"))
                .andExpect(jsonPath("$.months[1].payable").value(2500000))
                .andExpect(jsonPath("$.months[1].paid").value(1500000))
                .andExpect(jsonPath("$.months[1].outstanding").value(1000000))
                .andExpect(jsonPath("$.months[1].status").value("PARTIAL"))
                // due 31/12/2026, 20 days late at 0.03%/day on 1,000,000
                .andExpect(jsonPath("$.months[1].lateDays").value(20))
                .andExpect(jsonPath("$.months[1].interest").value(6000))
                .andExpect(jsonPath("$.months[1].employeeArrears").value(200000))
                .andExpect(jsonPath("$.months[2].status").value("NONE"))
                .andExpect(jsonPath("$.outstanding").value(1000000));
        mvc.perform(post("/api/v1/payroll/si-debts/employees/" + debtId + "/recover").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":200000,\"version\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RECOVERED"))
                .andExpect(jsonPath("$.recoveries.length()").value(2));

        String other = mvc.perform(post("/api/v1/payroll/si-debts/employees").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"employmentId":"%s","originMonth":"2026-10-01","owedAmount":50000}"""
                                .formatted(a.employmentId())))
                .andReturn().getResponse().getContentAsString();
        UUID otherId = UUID.fromString(JsonPath.read(other, "$.id"));
        mvc.perform(post("/api/v1/payroll/si-debts/employees/" + otherId + "/waive").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(post("/api/v1/payroll/si-debts/employees/" + otherId + "/waive").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Nghỉ việc\",\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WAIVED"));
        mvc.perform(get("/api/v1/payroll/si-debts/employees").param("legalEntityId", c.le().toString())
                        .param("status", "OPEN").with(as(u)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));

        // a viewer reads the report but cannot record
        TestUser viewer = F.user(c, "PAY_SI_DEBT_VIEW", PayrollPermissions.SI_DEBT_VIEW);
        mvc.perform(get("/api/v1/payroll/si-debts/payments").param("legalEntityId", c.le().toString())
                        .param("fromMonth", "2026-10-01").param("toMonth", "2026-12-01").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
        mvc.perform(post("/api/v1/payroll/si-debts/payments").with(as(viewer)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"legalEntityId":"%s","contributionMonth":"2026-12-01","amount":1}"""
                                .formatted(c.le())))
                .andExpect(status().isForbidden());
    }
}

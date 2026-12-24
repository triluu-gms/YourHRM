package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;

/**
 * BR-PAY-006 (Phase 2): the formula IDE. A trial evaluates a draft text for one employee and pay period with the
 * values it read and the effect on the components that use the formula and on the totals, storing nothing; a text
 * that does not compile answers its diagnostics. Two versions (or a version and a text) are compared line by line.
 */
class FormulaIdeIT extends PayP2Dev1TestBase {

    @Test
    void aDraftIsTriedOnOneEmployeeAndVersionsAreCompared() throws Exception {
        World w = world("pay-formula-ide", PayrollPermissions.COMPONENT_VIEW, PayrollPermissions.COMPONENT_UPDATE,
                PayrollPermissions.FORMULA_VIEW, PayrollPermissions.FORMULA_UPDATE, PayrollPermissions.FORMULA_TRIAL,
                PayrollPermissions.COMPENSATION_VIEW, PayrollPermissions.COMPENSATION_UPDATE);
        salary(w, "GROSS", "20000000", null, null, null);
        UUID formula = id(send(w.admin(), post("/api/v1/payroll/formulas"), """
                {"code":"F_ALW","name":"Phụ cấp 1%","resultType":"DECIMAL"}""").andExpect(status().isCreated()));
        UUID v1 = id(send(w.admin(), post("/api/v1/payroll/formulas/" + formula + "/versions"), """
                {"validFrom":"2026-01-01","expression":"ELEMENT(\\"BASE_SALARY\\") * 0.01"}""")
                .andExpect(status().isCreated()));
        send(w.admin(), post("/api/v1/payroll/formulas/" + formula + "/versions/" + v1 + "/publish"),
                "{\"version\":0,\"closeOpenEnded\":false}").andExpect(status().isOk());
        UUID component = id(send(w.admin(), post("/api/v1/payroll/components"), """
                {"code":"ALW_F","nameVi":"Phụ cấp công thức","type":"ALLOWANCE"}""").andExpect(status().isCreated()));
        UUID cv = id(send(w.admin(), post("/api/v1/payroll/components/" + component + "/versions"), """
                {"validFrom":"2026-01-01","calcMethod":"FORMULA","formulaId":"%s","payslipGroup":"THU_NHAP",
                 "displayOrder":10}""".formatted(formula)).andExpect(status().isCreated()));
        send(w.admin(), post("/api/v1/payroll/components/" + component + "/versions/" + cv + "/activate"),
                "{\"version\":0,\"closeOpenEnded\":false}").andExpect(status().isOk());
        UUID structure = id(send(w.admin(), post("/api/v1/payroll/salary-structures"), """
                {"code":"VP","name":"Văn phòng","criteria":{"legalEntityId":"%s"},"validFrom":"2026-01-01"}"""
                .formatted(w.le())).andExpect(status().isCreated()));
        send(w.admin(), put("/api/v1/payroll/salary-structures/" + structure + "/lines"), """
                {"version":0,"lines":[{"componentId":"%s","calcOrder":1}]}""".formatted(component))
                .andExpect(status().isOk());
        send(w.admin(), post("/api/v1/payroll/salary-structures/" + structure + "/status"),
                "{\"status\":\"ACTIVE\",\"version\":1}").andExpect(status().isOk());

        // the draft doubles the rate: 2% of 20,000,000; the published 1% stays in force for runs
        send(w.admin(), post("/api/v1/payroll/formulas/" + formula + "/trial"), """
                {"employmentId":"%s","payPeriodId":"%s","ignoreTimesheet":true,
                 "expression":"ELEMENT(\\"BASE_SALARY\\") * 0.02"}""".formatted(w.employment(), w.period()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.value").value(400000))
                .andExpect(jsonPath("$.reads[0].kind").value("ELEMENT"))
                .andExpect(jsonPath("$.reads[0].code").value("BASE_SALARY"))
                .andExpect(jsonPath("$.reads[0].value").value(20000000))
                .andExpect(jsonPath("$.components[0].code").value("ALW_F"))
                .andExpect(jsonPath("$.components[0].before").value(200000))
                .andExpect(jsonPath("$.components[0].after").value(400000))
                .andExpect(jsonPath("$.before.gross").value(20200000))
                .andExpect(jsonPath("$.after.gross").value(20400000))
                .andExpect(jsonPath("$.lines[?(@.code=='ALW_F')].amount").value(400000));
        // a saved version can be tried too
        send(w.admin(), post("/api/v1/payroll/formulas/" + formula + "/trial"), """
                {"employmentId":"%s","payPeriodId":"%s","ignoreTimesheet":true,"versionId":"%s"}"""
                .formatted(w.employment(), w.period(), v1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.value").value(200000));
        // a text that does not compile: its diagnostics, no calculation
        send(w.admin(), post("/api/v1/payroll/formulas/" + formula + "/trial"), """
                {"employmentId":"%s","payPeriodId":"%s","expression":"ELEMENT(\\"NOPE\\") *"}"""
                .formatted(w.employment(), w.period()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.errors[0].line").value(1));
        send(w.viewer(), post("/api/v1/payroll/formulas/" + formula + "/trial"), """
                {"employmentId":"%s","payPeriodId":"%s","expression":"1"}""".formatted(w.employment(), w.period()))
                .andExpect(status().isForbidden());

        // version history with compare: v2 adds a line
        // PAY-P2-09: one segment in the period, no note
        send(w.admin(), post("/api/v1/payroll/formulas/" + formula + "/trial"), """
                {"employmentId":"%s","payPeriodId":"%s","ignoreTimesheet":true,"versionId":"%s"}"""
                .formatted(w.employment(), w.period(), v1))
                .andExpect(jsonPath("$.segments").value(1)).andExpect(jsonPath("$.multiSegment").value(false));

        UUID v2 = id(send(w.admin(), post("/api/v1/payroll/formulas/" + formula + "/versions"), """
                {"validFrom":"2027-02-01","expression":"ELEMENT(\\"BASE_SALARY\\") * 0.01\\n+ 100000"}""")
                .andExpect(status().isCreated()));
        mvc.perform(get("/api/v1/payroll/formulas/" + formula + "/compare").param("from", v1.toString())
                        .param("to", v2.toString()).with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fromVersionNo").value(1))
                .andExpect(jsonPath("$.toVersionNo").value(2))
                .andExpect(jsonPath("$.added").value(1))
                .andExpect(jsonPath("$.removed").value(0))
                .andExpect(jsonPath("$.lines[0].op").value("EQUAL"))
                .andExpect(jsonPath("$.lines[1].op").value("ADDED"))
                .andExpect(jsonPath("$.lines[1].newLine").value(2));
        send(w.admin(), post("/api/v1/payroll/formulas/" + formula + "/compare"), """
                {"fromVersionId":"%s","toText":"ELEMENT(\\"BASE_SALARY\\") * 0.01"}""".formatted(v1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.identical").value(true));
    }

    /** PAY-P2-09: a salary change on 16 January splits the period: the trial says it has two segments. */
    @Test
    void aSalaryChangeMidPeriodIsFlaggedAsMultiSegment() throws Exception {
        World w = world("pay-formula-ide-seg", PayrollPermissions.FORMULA_VIEW, PayrollPermissions.FORMULA_UPDATE,
                PayrollPermissions.FORMULA_TRIAL);
        UUID first = salary(w, "GROSS", "20000000", null, null, null);
        LocalDate jan16 = LocalDate.of(2027, 1, 16);
        version(w, first, first, "20000000", JAN1.minusYears(1), jan16);
        version(w, Ids.newId(), null, "30000000", jan16, null);
        UUID formula = id(send(w.admin(), post("/api/v1/payroll/formulas"), """
                {"code":"F_SEG","name":"Thử","resultType":"DECIMAL"}""").andExpect(status().isCreated()));
        send(w.admin(), post("/api/v1/payroll/formulas/" + formula + "/trial"), """
                {"employmentId":"%s","payPeriodId":"%s","ignoreTimesheet":true,
                 "expression":"ELEMENT(\\"BASE_SALARY\\") * 0.01"}""".formatted(w.employment(), w.period()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.segments").value(2)).andExpect(jsonPath("$.multiSegment").value(true));
    }

    /** A salary-record version {@code record} (correcting {@code corrects} when given), valid {@code from..to}. */
    private void version(World w, UUID record, UUID corrects, String base, LocalDate from, LocalDate to)
            throws Exception {
        SalaryChanged e = new SalaryChanged(w.tenant(), w.le(), w.person(), w.employment(), from,
                corrects == null ? "CHANGE" : "CORRECTION", corrects == null ? record : Ids.newId(), corrects, "GROSS",
                "MONTHLY", new BigDecimal(base), null, List.of(), null, "VND", null, null, null, List.of(), "CHANGE",
                null, from, to, null, null, null, null, false, null, false);
        in(w.admin(), () -> {
            events.publishEvent(e);
            return null;
        });
    }
}

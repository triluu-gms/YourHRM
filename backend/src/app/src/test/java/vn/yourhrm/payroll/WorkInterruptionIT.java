package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.api.AssignmentEvents.TemporaryTransferChanged;
import vn.yourhrm.people.api.AssignmentEvents.WageProtection;
import vn.yourhrm.people.api.ContractEvents.ContractChanged;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Contract suspension and temporary transfer (US-PAY-053, decision P14-06): People's ContractChanged(SUSPENDED /
 * RESUMED) stops and resumes the pay of the working days (no timesheet), TemporaryTransferChanged protects the wage
 * (the previous wage for its first working days, then at least 85 % of it [verify-legal]) on a traceable
 * {@code WAGE_PROTECTION} line; both are in the run snapshot (replay); a change reaching into a paid month is a retro
 * case.
 */
class WorkInterruptionIT extends RunWorldSupport {

    ContractChanged contract(World w, Emp e, String subtype, LocalDate effective, UUID suspension) {
        return new ContractChanged(w.tenant(), w.le(), e.person(), e.employment(), effective, subtype, Ids.newId(),
                "HD-1", null, null, null, null, null, null, null, null, List.of(), suspension, "MILITARY_SERVICE",
                null, false, false, null);
    }

    TemporaryTransferChanged transfer(World w, Emp e, String status, LocalDate effective, UUID assignment) {
        return new TemporaryTransferChanged(w.tenant(), w.le(), e.person(), e.employment(), effective, status,
                assignment, Ids.newId(), JAN1, null, Ids.newId(), null, null, 20, null,
                new WageProtection(5, new BigDecimal("85"), true), false, null);
    }

    BigDecimal amount(UUID run, Emp e, String code) {
        return ADMIN.queryForObject("""
                select sum(l.amount) from pay.result_line l where l.run_id = ? and l.employment_id = ?
                   and l.component_code = ?""", BigDecimal.class, run, e.employment(), code);
    }

    @Test
    void suspensionsStopPayAndTransfersProtectTheWage() throws Exception {
        World w = world("pay-interruption", "20000000", "15000000");
        Emp a = w.emps().get(0);
        Emp b = w.emps().get(1);
        UUID suspension = Ids.newId();
        UUID assignment = Ids.newId();
        // A is suspended from 18 January; B is transferred from 1 January at 12,000,000
        in(w.pay(), () -> events.publishEvent(contract(w, a, "SUSPENDED", LocalDate.of(2027, 1, 18), suspension)));
        salaryChange(w, b, JAN1, "12000000");
        in(w.pay(), () -> events.publishEvent(transfer(w, b, "STARTED", JAN1, assignment)));

        UUID jan = run(w, JAN1, "REGULAR");
        calculate(w, jan).andExpect(status().isOk());
        // 10 of 21 working days suspended
        assertThat(amount(jan, a, "SUSPENSION_UNPAID")).isEqualByComparingTo("-9523810");
        // 5 working days at 15M, 16 at 85 % of it: (3M x 5 + 0.75M x 16) / 21
        assertThat(amount(jan, b, "WAGE_PROTECTION")).isEqualByComparingTo("1285714");
        mvc.perform(get(BASE + "/" + jan + "/employees/" + b.employment()).with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[?(@.componentCode=='WAGE_PROTECTION')].detail").value("TEMP_TRANSFER"))
                .andExpect(jsonPath("$.lines[?(@.componentCode=='WAGE_PROTECTION')].quantity").value(21.0));
        postJson(w.pay(), BASE + "/" + jan + "/reproduce", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(2));

        // A resumes on 25 January: 5 working days suspended
        in(w.pay(), () -> events.publishEvent(contract(w, a, "RESUMED", LocalDate.of(2027, 1, 25), suspension)));
        calculate(w, jan).andExpect(status().isOk());
        assertThat(amount(jan, a, "SUSPENSION_UNPAID")).isEqualByComparingTo("-4761905");

        // January paid; the transfer is ended back-dated: a TRANSFER retro case for B
        closeAttendance(w, JAN1, 21, null);
        approve(w, jan);
        in(w.pay(), () -> events.publishEvent(transfer(w, b, "ENDED", LocalDate.of(2027, 1, 20), assignment)));
        assertThat(ADMIN.queryForObject("""
                select array_to_string(causes, ',') from pay.retro_case where employment_id = ? and status = 'DETECTED'""",
                String.class, b.employment())).isEqualTo("TRANSFER");
        assertThat(ADMIN.queryForObject("""
                select valid_to from pay.ext_hr_work_interruption where source_id = ?""", LocalDate.class, assignment))
                .isEqualTo(LocalDate.of(2027, 1, 19));
    }
}

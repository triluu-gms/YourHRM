package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Decision PAY-P2C-01 (BR-PAY-049): the open employee SI arrears are recovered automatically by the next run, as
 * STATUTORY deductions of the system component SI_ARREARS_RECOVERY after SI and PIT, the oldest first, never below a
 * zero net (the rest stays OPEN); the approval records the recoveries, the unlock takes them back, and the legal
 * entity can switch the automatic recovery off.
 */
class SiArrearsRecoveryIT extends RunWorldSupport {

    static final String CODE = "SI_ARREARS_RECOVERY";

    UUID arrear(World w, LocalDate origin, String owed) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into pay.si_debt_employee (tenant_id, id, legal_entity_id, employment_id, person_id,
                       origin_month, owed_amount, source)
                values (?, ?, ?, ?, ?, ?, ?, 'MANUAL')""", w.tenant(), id, w.le(), w.emp().employment(),
                w.emp().person(), java.sql.Date.valueOf(origin), new BigDecimal(owed));
        return id;
    }

    Map<String, Object> debt(UUID id) {
        return ADMIN.queryForMap("select status, recovered_amount from pay.si_debt_employee where id = ?", id);
    }

    BigDecimal lines(UUID run, String code) {
        return ADMIN.queryForObject("""
                select coalesce(sum(l.amount), 0) from pay.result_line l
                 where l.run_id = ? and l.component_code = ?
                   and l.run_employee_id = (select id from pay.run_employee where run_id = ?
                                             order by calc_seq desc limit 1)""",
                BigDecimal.class, run, code, run);
    }

    BigDecimal net(UUID run) {
        return ADMIN.queryForObject("""
                select net_amount from pay.run_employee where run_id = ? order by calc_seq desc limit 1""",
                BigDecimal.class, run);
    }

    @Test
    void arrearsAreRecoveredOldestFirstRecordedAndTakenBackOnUnlock() throws Exception {
        World w = world("pay-si-arrears");
        UUID older = arrear(w, LocalDate.of(2026, 11, 1), "1000000");
        UUID newer = arrear(w, LocalDate.of(2026, 12, 1), "90000000");
        UUID notYet = arrear(w, JAN1, "500000"); // arose in the run's own month: not recovered by it
        closeAttendance(w, JAN1, 26, null);
        UUID run = run(w, JAN1, "REGULAR");
        approve(w, run);

        // the whole net goes to the arrears: 1,000,000 of the older one, the rest of the newer one, net 0
        BigDecimal recovered = lines(run, CODE);
        assertThat(net(run)).isEqualByComparingTo("0");
        assertThat(recovered).isGreaterThan(new BigDecimal("1000000"));
        assertThat(ADMIN.queryForMap("""
                select component_type, is_system from pay.salary_component where tenant_id = ? and code = ?""",
                w.tenant(), CODE)).containsEntry("component_type", "DEDUCTION").containsEntry("is_system", true);
        assertThat(debt(older)).containsEntry("status", "RECOVERED");
        assertThat((BigDecimal) debt(older).get("recovered_amount")).isEqualByComparingTo("1000000");
        assertThat(debt(newer)).containsEntry("status", "OPEN");
        assertThat((BigDecimal) debt(newer).get("recovered_amount"))
                .isEqualByComparingTo(recovered.subtract(new BigDecimal("1000000")));
        assertThat((BigDecimal) debt(notYet).get("recovered_amount")).isEqualByComparingTo("0");
        assertThat(ADMIN.queryForList("""
                select kind from pay.si_debt_recovery where run_id = ? order by created_at""", String.class, run))
                .containsExactly("RUN", "RUN");

        // unlock with a second approver: both recoveries are taken back (REVERSAL rows), the arrears OPEN again
        String req = postJson(w.pay(), BASE + "/" + run + "/unlock-requests", "{\"reason\":\"wrong arrears\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        decide(w.owner(), UUID.fromString(JsonPath.read(req, "$.id")));
        assertThat(PayrollRunIT.runStatus(run)).isEqualTo("UNLOCKED");
        assertThat(debt(older)).containsEntry("status", "OPEN");
        assertThat((BigDecimal) debt(older).get("recovered_amount")).isEqualByComparingTo("0");
        assertThat((BigDecimal) debt(newer).get("recovered_amount")).isEqualByComparingTo("0");
        assertThat(ADMIN.queryForList("""
                select kind from pay.si_debt_recovery where run_id = ? order by created_at""", String.class, run))
                .containsExactly("RUN", "RUN", "REVERSAL", "REVERSAL");

        // the legal entity switches the automatic recovery off: the recalculated run deducts nothing
        mvc.perform(put("/api/v1/core/settings/pay.si_arrears.auto_recover").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"level\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\",\"value\":false}"))
                .andExpect(status().isOk());
        calculate(w, run).andExpect(status().isOk());
        assertThat(lines(run, CODE)).isEqualByComparingTo("0");
        assertThat(net(run)).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    void theSystemComponentKeepsItsFlagsLocked() throws Exception {
        World w = world("pay-si-arrears-flags");
        arrear(w, LocalDate.of(2026, 12, 1), "300000");
        closeAttendance(w, JAN1, 26, null);
        UUID run = run(w, JAN1, "REGULAR");
        calculate(w, run).andExpect(status().isOk());
        assertThat(lines(run, CODE)).isEqualByComparingTo("300000");
        UUID component = ADMIN.queryForObject("select id from pay.salary_component where tenant_id = ? and code = ?",
                UUID.class, w.tenant(), CODE);
        // a PIT-deductible version (EXEMPT deduction) is refused by the API and by the database
        postJson(w.pay(), "/api/v1/payroll/components/" + component + "/versions", """
                {"validFrom":"2030-01-01","calcMethod":"MANUAL","flags":{"pitTreatment":"EXEMPT"}}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("component-flags-locked"));
        postJson(w.pay(), "/api/v1/payroll/components/" + component + "/versions", """
                {"validFrom":"2030-01-01","calcMethod":"MANUAL","flags":{"pitTreatment":"TAXABLE"}}""")
                .andExpect(status().isCreated());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update("""
                insert into pay.component_version (tenant_id, component_id, valid_from, calc_method, pit_treatment)
                values (?, ?, '2027-01-01', 'MANUAL', 'EXEMPT')""", w.tenant(), component))
                .hasMessageContaining("SI_ARREARS_RECOVERY");
    }
}

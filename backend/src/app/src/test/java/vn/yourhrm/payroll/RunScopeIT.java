package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/**
 * BR-PAY-073 (Payroll P2 Dev2): runs for a subset, one employee or as a simulation through
 * {@code /api/v1/payroll/run-scopes}; a simulation never posts (no PIT withholding, no status event, never submitted)
 * and never stands in the way of the live run of the period; a live REGULAR subset holds the T&amp;A period like the
 * full run and is approved the usual way.
 */
class RunScopeIT extends RunWorldSupport {

    static final String SCOPES = "/api/v1/payroll/run-scopes";
    static final LocalDate FEB1 = LocalDate.of(2027, 2, 1);

    ResultActions scoped(World w, LocalDate start, String type, String mode, String kind, String population)
            throws Exception {
        return postJson(w.pay(), SCOPES, """
                {"payGroupId":"%s","payPeriodId":"%s","runType":"%s","mode":%s,"scopeKind":%s,"population":%s}"""
                .formatted(w.group(), period(w, start), type, mode == null ? "null" : "\"" + mode + "\"",
                        kind == null ? "null" : "\"" + kind + "\"", population == null ? "null" : population));
    }

    static UUID runId(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.run.id"));
    }

    @Test
    void aSimulationIsCalculatedButNeverPostedNorSubmittedAndNeverBlocksTheLiveRun() throws Exception {
        World w = world("pay-scope-sim", "20000000", "15000000", "12000000");
        closeAttendance(w, JAN1, 26, null);
        String one = "{\"employeeNos\":[\"%s\"]}".formatted(w.emps().get(0).no());

        UUID sim = runId(scoped(w, JAN1, "REGULAR", "SIMULATION", "SINGLE", one)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.scope.scopeKind").value("SINGLE"))
                .andExpect(jsonPath("$.scope.mode").value("SIMULATION"))
                .andExpect(jsonPath("$.scope.population.employmentIds[0]").value(w.emps().get(0).employment()
                        .toString()))
                .andExpect(jsonPath("$.run.runNo").value(org.hamcrest.Matchers.containsString("REGULAR-SIM"))));
        calculate(w, sim).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CALCULATED"))
                .andExpect(jsonPath("$.calcMode").value("PROVISIONAL"))
                .andExpect(jsonPath("$.totals.headcount").value(1))
                .andExpect(jsonPath("$.totals.gross").value(20000000));
        assertThat(ADMIN.queryForObject("select count(*) from pay.pit_withholding where run_id = ?", Integer.class,
                sim)).as("a simulation writes no PIT withholding").isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.outbox_event
                 where aggregate_id = ? and event_type = 'pay.PayrollRunStatusChanged'""", Integer.class, sim))
                .as("a simulation publishes no status event").isZero();
        mvc.perform(get(BASE + "/" + sim + "/exceptions").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.run[?(@.code=='SIMULATION_RUN')].severity").value("WARN"))
                .andExpect(jsonPath("$.run[?(@.code=='ATTENDANCE_NOT_CLOSED')]").isEmpty());
        postJson(w.pay(), BASE + "/" + sim + "/submit", "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("run-simulation"));
        assertThatThrownBy(() -> ADMIN.update("""
                update pay.payroll_run set status = 'SUBMITTED', calc_mode = 'FINAL', submitted_at = now()
                 where id = ?""", sim)).as("the database refuses it too").isInstanceOf(Exception.class);

        // the live run of the period is created and approved next to the simulation; a second simulation is fine
        UUID live = run(w, JAN1, "REGULAR");
        UUID sim2 = runId(scoped(w, JAN1, "REGULAR", "SIMULATION", null, """
                {"employeeNos":["%s","%s"]}""".formatted(w.emps().get(0).no(), w.emps().get(1).no()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.scope.scopeKind").value("SUBSET")));
        calculate(w, sim2).andExpect(status().isOk()).andExpect(jsonPath("$.totals.headcount").value(2));
        // ... but not a second live REGULAR run
        scoped(w, JAN1, "REGULAR", null, null, one).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("run-exists"));
        approve(w, live);
        assertThat(ADMIN.queryForObject("select headcount from pay.payroll_run where id = ?", Integer.class, live))
                .isEqualTo(3);
        mvc.perform(get(SCOPES).param("payPeriodId", period(w, JAN1).toString()).with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.runId=='%s')].mode".formatted(live)).value("LIVE"))
                .andExpect(jsonPath("$[?(@.runId=='%s')].scopeKind".formatted(live)).value("FULL"))
                .andExpect(jsonPath("$[?(@.runId=='%s')].mode".formatted(sim)).value("SIMULATION"));
        // the simulation can still be cancelled; it never became a payment
        postJson(w.pay(), BASE + "/" + sim + "/cancel", "{\"reason\":\"xem xong\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void aLiveSubsetHoldsThePeriodAndIsApprovedAndItsScopeCanBeChangedBeforeSubmit() throws Exception {
        World w = world("pay-scope-live", "20000000", "15000000", "12000000");
        // what is refused
        scoped(w, FEB1, "REGULAR", null, "SINGLE", """
                {"employeeNos":["%s","%s"]}""".formatted(w.emps().get(0).no(), w.emps().get(1).no()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("scope-single-needs-one-employment"));
        scoped(w, FEB1, "FINAL_SETTLEMENT", "SIMULATION", null, null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("simulation-not-allowed"));
        scoped(w, FEB1, "REGULAR", null, null, "{\"employeeNos\":[\"NOPE\"]}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("population-employee-unknown"));

        UUID run = runId(scoped(w, FEB1, "REGULAR", "LIVE", "SINGLE", """
                {"employeeNos":["%s"]}""".formatted(w.emps().get(1).no())).andExpect(status().isCreated()));
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.totals.headcount").value(1));
        mvc.perform(get(BASE + "/" + run + "/exceptions").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.run[?(@.code=='SCOPE_PARTIAL')].severity").value("WARN"))
                .andExpect(jsonPath("$.run[?(@.code=='POPULATION_DIFFERENCE')]").isEmpty());

        send(w.pay(), put(SCOPES + "/" + run), """
                {"population":{"employeeNos":["%s","%s"]}}""".formatted(w.emps().get(1).no(), w.emps().get(2).no()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.status").value("DRAFT"))
                .andExpect(jsonPath("$.scope.scopeKind").value("SUBSET"));
        closeAttendance(w, FEB1, 24, null);
        approve(w, run);
        assertThat(ADMIN.queryForObject("select headcount from pay.payroll_run where id = ?", Integer.class, run))
                .isEqualTo(2);
        assertThat(ADMIN.queryForList("""
                select hold_status from pay.run_attendance_version where payroll_run_id = ? and superseded_at is null""",
                String.class, run)).as("the subset held (then consumed) the PERIOD version")
                .isNotEmpty().allMatch(s -> s.equals("ACTIVE") || s.equals("CONSUMED"));
        send(w.pay(), put(SCOPES + "/" + run), "{\"population\":null}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("run-not-open"));
    }
}

package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.attendance.api.RetroDeltaCreated;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs;
import vn.yourhrm.people.api.EmploymentEvents.PrimaryEmploymentChanged;
import vn.yourhrm.people.api.FamilyEvents.DependantChanged;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.TestEntitlements;

/**
 * Automatic retro detection (US-PAY-085, decision P14-02): after January is approved, a salary change from mid
 * January, a dependant registered from January, a T&amp;A retro delta, a PIT-primary change and a legal pack with a
 * past effective date become retro work items per employee x origin period; nothing is detected twice; an unlock of
 * the origin run voids its open cases.
 */
class RetroDetectionIT extends RunWorldSupport {

    @Autowired
    PayrollLegalPackJobs jobs;

    static final String RETRO = "/api/v1/payroll/retro";

    String cases(World w, UUID employment) {
        return "select string_agg(array_to_string(causes, '+') || ':' || status, ',' order by detected_at)"
                + " from pay.retro_case where tenant_id = '" + w.tenant() + "' and employment_id = '" + employment
                + "'";
    }

    @Test
    void noRetroWorkIsCreatedWherePayrollEnded() throws Exception {
        World w = world("pay-retro-ended", "20000000");
        Emp a = w.emps().get(0);
        closeAttendance(w, JAN1, 26, null);
        approve(w, run(w, JAN1, "REGULAR"));
        // BR-SAAS-008 / US-SAAS-007: payroll ended for the legal entity, its runs stay readable
        TestEntitlements.set(w.tenant(), "module.pay", w.le(), Access.READ_ONLY);

        salaryChange(w, a, LocalDate.of(2027, 1, 16), "22000000");
        postJson(w.pay(), RETRO + "/detect", "{\"legalEntityId\":\"" + w.le() + "\"}")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("feature-read-only"));
        in(w.pay(), () -> events.publishEvent(new RetroDeltaCreated(w.tenant(), w.le(), a.employment(), Ids.newId(),
                JAN1, Ids.newId(), Ids.newId(), Ids.newId(), 1, List.of(new RetroDeltaCreated.Item(JAN1,
                        "WORKED_DAYS", "DAY", new BigDecimal("-2"), false)))));
        TenantContext.callWith(new TenantContext(w.tenant(), null, null, "pack", null),
                () -> jobs.onLegalPackPublished(new LegalParameterPackPublished(999, 998, Set.of("PIT.BRACKETS"),
                        List.of(JAN1))));
        assertThat(ADMIN.queryForObject(cases(w, a.employment()), String.class)).isNull();

        // entitled again: the scan finds the salary change
        TestEntitlements.set(w.tenant(), "module.pay", w.le(), Access.ENABLED);
        postJson(w.pay(), RETRO + "/detect", "{\"legalEntityId\":\"" + w.le() + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.detected").value(1));
    }

    @Test
    void pastChangesBecomeRetroCasesPerEmployeeAndOriginPeriod() throws Exception {
        World w = world("pay-retro-detect", "20000000", "15000000");
        Emp a = w.emps().get(0);
        Emp b = w.emps().get(1);
        closeAttendance(w, JAN1, 26, null);
        UUID jan = run(w, JAN1, "REGULAR");
        approve(w, jan);

        postJson(w.pay(), RETRO + "/detect", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.detected").value(0));

        // People: A's salary from 16 January, B's dependant from January (recorded after the run)
        salaryChange(w, a, LocalDate.of(2027, 1, 16), "22000000");
        // a raise from February is not retro for January
        salaryChange(w, b, LocalDate.of(2027, 2, 1), "16000000");
        in(w.pay(), () -> events.publishEvent(new DependantChanged(w.tenant(), w.le(), b.person(), b.employment(),
                JAN1, "ADDED", Ids.newId(), Ids.newId(), "CHILD", "NEW", JAN1, null, null, null, null, false)));

        postJson(w.pay(), RETRO + "/detect", "{\"legalEntityId\":\"" + w.le() + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.detected").value(2))
                .andExpect(jsonPath("$.cases[?(@.employmentId=='" + a.employment() + "')].causes[0]")
                        .value("SALARY"))
                .andExpect(jsonPath("$.cases[?(@.employmentId=='" + b.employment() + "')].causes[0]")
                        .value("DEPENDANT"))
                .andExpect(jsonPath("$.cases[0].originRunId").value(jan.toString()))
                .andExpect(jsonPath("$.cases[0].originPeriodMonth").value("2027-01-01"))
                .andExpect(jsonPath("$.cases[0].status").value("DETECTED"));
        // the same changes are not detected twice
        postJson(w.pay(), RETRO + "/detect", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.detected").value(0));
        // another legal entity's user sees nothing
        mvc.perform(get(RETRO + "/cases").with(as(w.other()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        postJson(w.other(), RETRO + "/detect", "{\"legalEntityId\":\"" + w.le() + "\"}")
                .andExpect(status().isNotFound());

        // T&A retro delta of January (IF-PAY-C-25) for B: added to B's open case
        in(w.pay(), () -> events.publishEvent(new RetroDeltaCreated(w.tenant(), w.le(), b.employment(), Ids.newId(),
                JAN1, Ids.newId(), Ids.newId(), Ids.newId(), 1, List.of(new RetroDeltaCreated.Item(JAN1,
                        "WORKED_DAYS", "DAY", new BigDecimal("-2"), false)))));
        assertThat(ADMIN.queryForObject(cases(w, b.employment()), String.class))
                .isEqualTo("ATTENDANCE+DEPENDANT:DETECTED");

        // PIT-primary employment of A from January
        in(w.pay(), () -> events.publishEvent(new PrimaryEmploymentChanged(w.tenant(), w.le(), a.person(),
                a.employment(), JAN1, "PIT_FAMILY_DEDUCTION", null, JAN1, null, "EMPLOYEE_REGISTRATION",
                a.employment())));
        assertThat(ADMIN.queryForObject(cases(w, a.employment()), String.class))
                .isEqualTo("PRIMARY_EMPLOYMENT+SALARY:DETECTED");

        // a legal pack with a past effective date: every employee of the approved run
        TenantContext.callWith(new TenantContext(w.tenant(), null, null, "pack", null),
                () -> jobs.onLegalPackPublished(new LegalParameterPackPublished(999, 998, Set.of("PIT.BRACKETS"),
                        List.of(JAN1))));
        assertThat(ADMIN.queryForObject(cases(w, a.employment()), String.class))
                .isEqualTo("LEGAL_PACK+PRIMARY_EMPLOYMENT+SALARY:DETECTED");

        // cancel needs a reason; a cancelled case stays cancelled
        UUID caseB = ADMIN.queryForObject("select id from pay.retro_case where employment_id = ?", UUID.class,
                b.employment());
        postJson(w.pay(), RETRO + "/cases/" + caseB + "/cancel", "{\"reason\":\" \"}")
                .andExpect(status().isUnprocessableContent());
        postJson(w.pay(), RETRO + "/cases/" + caseB + "/cancel", "{\"reason\":\"paid by hand\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        postJson(w.pay(), RETRO + "/detect", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.detected").value(0));
        mvc.perform(get(RETRO + "/cases").param("status", "detected").with(as(w.pay())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].causeRefs.length()").value(3));

        // the origin run is unlocked: its open cases are void
        String req = postJson(w.pay(), BASE + "/" + jan + "/unlock-requests", "{\"reason\":\"retro\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        decide(w.owner(), UUID.fromString(com.jayway.jsonpath.JsonPath.read(req, "$.id")));
        assertThat(ADMIN.queryForObject(cases(w, a.employment()), String.class))
                .isEqualTo("LEGAL_PACK+PRIMARY_EMPLOYMENT+SALARY:CANCELLED");
    }
}

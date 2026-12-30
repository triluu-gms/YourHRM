package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayrollResidencyJobs;
import vn.yourhrm.payroll.internal.application.jobs.PayrollPeriodicJobs;
import vn.yourhrm.payroll.internal.application.jobs.PayrollPeriodicJobs.JobRun;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.people.PersonTestData;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.PersonEvents.PersonalDataChanged;
import vn.yourhrm.people.api.PersonEvents.PresencePeriod;
import vn.yourhrm.people.api.PersonEvents.TaxResidency;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * The 183-day residency check (US-PAY-077, BR-PAY-065): stays in Vietnam projected from People, the check of a legal
 * entity compared with People's status, a difference sent to People's review queue as a proposal (IN-32), the sent row
 * ACCEPTED once People approves, and the monthly job. Threshold 183 days is the BRD example ({@code [verify-legal]}).
 */
class ResidencyCheckIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    PayrollResidencyJobs jobs;

    @Autowired
    PayrollPeriodicJobs periodic;

    @BeforeAll
    static void referenceData() {
        PersonTestData.adminUnits(ADMIN);
    }

    void hire(TestUser u, UUID tenant, UUID le, UUID person, UUID employment, String no) throws Exception {
        SimulationIT.in(u, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1, false, "NEW", no, "NV " + no,
                    JAN1, null, null, "EMPLOYEE", null, null, null, null, null, null, null, null, null, null,
                    List.of()));
            return null;
        });
    }

    void personal(TestUser u, UUID tenant, UUID person, TaxResidency residency, PresencePeriod stay) throws Exception {
        SimulationIT.in(u, () -> {
            events.publishEvent(new PersonalDataChanged(tenant, person, JAN1,
                    List.of(residency != null ? "tax_residency" : "vn_presence"), null, residency, stay,
                    residency != null ? "TAX_RESIDENCY_APPROVED" : "PRESENCE_CHANGED"));
            return null;
        });
    }

    @Test
    void daysInVietnamAreCheckedAndDifferencesProposedToPeople() throws Exception {
        UUID tenant = FIX.tenant("pay-residency");
        String suffix = tenant.toString().substring(24);
        PersonTestData.codes(ADMIN, tenant);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_RES", false, PayrollPermissions.PIT_VIEW, PayrollPermissions.PIT_UPDATE);
        TestUser cb = FIX.user(tenant, "cb-" + suffix + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser le2Only = FIX.user(tenant, "cb2-" + suffix + "@test.local");
        FIX.assign(le2Only, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);

        UUID expat = PPL.person(tenant, "Smith", "John", LocalDate.of(1985, 3, 1));
        UUID visitor = PPL.person(tenant, "Kim", "Lee", LocalDate.of(1990, 6, 1));
        UUID local = PPL.person(tenant, "Nguyễn", "Văn Nội", LocalDate.of(1992, 1, 1));
        UUID eExpat = Ids.newId();
        UUID eVisitor = Ids.newId();
        hire(cb, tenant, le, expat, eExpat, "EX-" + suffix);
        hire(cb, tenant, le, visitor, eVisitor, "VI-" + suffix);
        hire(cb, tenant, le, local, Ids.newId(), "LO-" + suffix);
        // the expat: in Vietnam since 1 Feb, People still says non-resident; the visitor: 60 days, non-resident
        personal(cb, tenant, expat, new TaxResidency(Ids.newId(), "NON_RESIDENT", "NOT_MET", JAN1, null, null, null,
                "APP"), null);
        personal(cb, tenant, expat, null, new PresencePeriod(Ids.newId(), LocalDate.of(2027, 2, 1), null));
        personal(cb, tenant, visitor, new TaxResidency(Ids.newId(), "NON_RESIDENT", "NOT_MET", JAN1, null, null,
                null, "APP"), null);
        personal(cb, tenant, visitor, null, new PresencePeriod(Ids.newId(), LocalDate.of(2027, 3, 1),
                LocalDate.of(2027, 4, 30)));
        assertThat(ADMIN.queryForObject("select count(*) from pay.ext_hr_presence_period where tenant_id = ?",
                Integer.class, tenant)).isEqualTo(2);

        // the threshold is a legal parameter
        mvc.perform(post("/api/v1/payroll/pit/residency-checks/run").param("legalEntityId", le.toString())
                        .param("taxYear", "2027").param("asOf", "2027-10-31").with(as(cb)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-parameter-missing"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.PIT_RESIDENCY_MIN_DAYS, new BigDecimal("183"));
        mvc.perform(post("/api/v1/payroll/pit/residency-checks/run").param("legalEntityId", le.toString())
                        .param("taxYear", "2027").param("asOf", "2027-10-31").with(as(le2Only)))
                .andExpect(status().isNotFound());

        String run = mvc.perform(post("/api/v1/payroll/pit/residency-checks/run")
                        .param("legalEntityId", le.toString()).param("taxYear", "2027").param("asOf", "2027-10-31")
                        .with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checked").value(2))
                .andExpect(jsonPath("$.flagged").value(1))
                .andReturn().getResponse().getContentAsString();
        Map<String, Object> ex = JsonPath.<List<Map<String, Object>>>read(run,
                "$.checks[?(@.employmentId == '" + eExpat + "')]").getFirst();
        assertThat(ex.get("daysInCalendarYear")).isEqualTo(273); // 1 Feb .. 31 Oct
        assertThat(ex.get("windowStart")).isEqualTo("2027-02-01");
        assertThat(ex.get("computedResidency")).isEqualTo("RESIDENT");
        assertThat(ex.get("computedBasis")).isEqualTo("DAYS_183");
        assertThat(ex.get("peopleResidency")).isEqualTo("NON_RESIDENT");
        assertThat(ex.get("mismatch")).isEqualTo(true);
        assertThat(ex.get("status")).isEqualTo("OPEN");
        Map<String, Object> vi = JsonPath.<List<Map<String, Object>>>read(run,
                "$.checks[?(@.employmentId == '" + eVisitor + "')]").getFirst();
        assertThat(vi.get("daysInCalendarYear")).isEqualTo(60);
        assertThat(vi.get("status")).isEqualTo("NO_ACTION");
        UUID exCheck = UUID.fromString((String) ex.get("id"));
        UUID viCheck = UUID.fromString((String) vi.get("id"));

        // only an OPEN check is sent or dismissed; another legal entity's user does not see it
        mvc.perform(post("/api/v1/payroll/pit/residency-checks/" + viCheck + "/dismiss").with(as(cb)))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/payroll/pit/residency-checks/" + exCheck + "/send").with(as(le2Only)))
                .andExpect(status().isNotFound());
        String sent = mvc.perform(post("/api/v1/payroll/pit/residency-checks/" + exCheck + "/send").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.sentAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        UUID proposal = UUID.fromString(JsonPath.read(sent, "$.peopleProposalId"));
        Map<String, Object> hr = ADMIN.queryForMap("""
                select person_id, status, basis, valid_from, days_in_vn, source, approval_status, proposal_ref
                  from hr.tax_residency where id = ?""", proposal);
        assertThat(hr.get("person_id")).isEqualTo(expat);
        assertThat(hr.get("status")).isEqualTo("RESIDENT");
        assertThat(hr.get("basis")).isEqualTo("DAYS_183");
        assertThat(hr.get("valid_from").toString()).isEqualTo("2027-01-01");
        assertThat(((Number) hr.get("days_in_vn")).intValue()).isEqualTo(273);
        assertThat(hr.get("source")).isEqualTo("PAYROLL_PROPOSAL");
        assertThat(hr.get("approval_status")).isEqualTo("PENDING_APPROVAL");
        assertThat(hr.get("proposal_ref")).isEqualTo(exCheck.toString());
        mvc.perform(post("/api/v1/payroll/pit/residency-checks/" + exCheck + "/send").with(as(cb)))
                .andExpect(status().isConflict());

        // re-run while People has not decided: the sent row stays SENT (recomputed in place)
        mvc.perform(post("/api/v1/payroll/pit/residency-checks/run").param("legalEntityId", le.toString())
                        .param("taxYear", "2027").param("asOf", "2027-11-30").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flagged").value(0))
                .andExpect(jsonPath("$.checks[?(@.id == '" + exCheck + "')].status").value("SENT"))
                .andExpect(jsonPath("$.checks[?(@.id == '" + exCheck + "')].daysInCalendarYear").value(303));

        // HR approves in People: the projection follows, and the monthly job marks the row ACCEPTED
        personal(cb, tenant, expat, new TaxResidency(proposal, "RESIDENT", "DAYS_183", JAN1, null, null, null,
                "PAYROLL_PROPOSAL"), null);
        PayrollResidencyJobs.Summary s = SimulationIT.in(cb, () -> jobs.runMonthly(LocalDate.of(2027, 11, 30)));
        assertThat(s.checked()).isEqualTo(2);
        assertThat(s.flagged()).isZero();
        mvc.perform(get("/api/v1/payroll/pit/residency-checks").param("legalEntityId", le.toString())
                        .param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.id == '" + exCheck + "')].status").value("ACCEPTED"))
                .andExpect(jsonPath("$[?(@.id == '" + exCheck + "')].mismatch").value(false))
                .andExpect(jsonPath("$[?(@.id == '" + exCheck + "')].employeeNo").value("EX-" + suffix));
        assertThat(ADMIN.queryForObject("select count(*) from pay.residency_check where tenant_id = ?",
                Integer.class, tenant)).isEqualTo(2);
        assertThat(s.failedLegalEntities()).isEmpty();

        // the scheduled monthly run (review X4): on 1 December, as of 30 November, without a user; a report is stored
        assertThat(PayrollPeriodicJobs.asOf(LocalDate.of(2027, 12, 1))).isEqualTo(LocalDate.of(2027, 11, 30));
        assertThat(PayrollPeriodicJobs.asOf(LocalDate.of(2028, 1, 1))).isEqualTo(LocalDate.of(2027, 12, 31));
        JobRun r = TenantContext.callWith(new TenantContext(tenant, null, "pay-residency-job", null, null),
                () -> periodic.residencyCheck(LocalDate.of(2027, 12, 1), LocalDate.of(2027, 11, 30)));
        assertThat(r.outcome()).isEqualTo("OK");
        assertThat(r.step().count()).isEqualTo(2);
        assertThat(r.step().items().getFirst()).containsEntry("asOf", "2027-11-30").containsEntry("flagged", 0);
        assertThat(ADMIN.queryForObject("""
                select trigger_type || ':' || outcome || ':' || run_on from pay.job_report
                 where tenant_id = ? and job_code = 'RESIDENCY_CHECK'""", String.class, tenant))
                .isEqualTo("SCHEDULED:OK:2027-12-01");
        assertThat(ADMIN.queryForObject("select count(*) from pay.residency_check where tenant_id = ?",
                Integer.class, tenant)).isEqualTo(2);
    }
}

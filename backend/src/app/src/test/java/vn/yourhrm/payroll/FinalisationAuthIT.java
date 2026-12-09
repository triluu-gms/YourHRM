package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.people.PersonTestData;
import vn.yourhrm.people.api.ContractEvents.ContractChanged;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * PIT finalisation eligibility and authorisation (US-PAY-079, BR-PAY-058): C&amp;B evaluates a legal entity's
 * employments with reasons (contract term from {@code people.ContractChanged}, employment at finalisation, another
 * employer in the year), the employee authorises on ESS with an other-income declaration and step-up, withdraws,
 * C&amp;B records a paper authorisation and overrides an undecidable reason, and an approved 05/QTT freezes them. The
 * minimum contract term 3 months is the BRD example ({@code [verify-legal]}). Tax year 2026 is evaluated today.
 */
class FinalisationAuthIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final LocalDate JAN1 = LocalDate.of(2026, 1, 1);
    static final String BASE = "/api/v1/payroll/pit/finalisation-authorisations";
    static final String ESS = "/api/v1/payroll/pit/ess/finalisation-authorisation";

    @Autowired
    ApplicationEventPublisher events;

    @BeforeAll
    static void referenceData() {
        PersonTestData.adminUnits(ADMIN);
    }

    /** ESS call with a fresh step-up authenticated token (acr=step-up, auth_time=now). */
    ResultActions postStepUp(TestUser user, String url, String json) throws Exception {
        return mvc.perform(post(url).with(PayslipWorld.ess(user, "step-up", Instant.now()))
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions postJson(TestUser user, String url, String json) throws Exception {
        return mvc.perform(post(url).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    void hire(TestUser u, UUID tenant, UUID le, UUID person, UUID employment, String no) throws Exception {
        SimulationIT.in(u, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1, false, "NEW", no, "NV " + no,
                    JAN1, null, null, "EMPLOYEE", null, null, null, null, null, null, null, null, null, null,
                    List.of()));
            return null;
        });
    }

    void contract(TestUser u, UUID tenant, UUID le, UUID person, UUID employment, String type, LocalDate start,
            LocalDate end) throws Exception {
        SimulationIT.in(u, () -> {
            events.publishEvent(new ContractChanged(tenant, le, person, employment, start, "SIGNED", Ids.newId(),
                    "HĐ-" + employment.toString().substring(30), type, start, end, null, null, null, null, null,
                    List.of(), null, null, null, false));
            return null;
        });
    }

    static Map<String, Object> row(String list, UUID employment) {
        return JsonPath.<List<Map<String, Object>>>read(list, "$[?(@.employmentId == '" + employment + "')]")
                .getFirst();
    }

    @Test
    void eligibilityIsEvaluatedAndEmployeesAuthoriseOnEss() throws Exception {
        UUID tenant = FIX.tenant("pay-pit-final-auth");
        String suffix = tenant.toString().substring(24);
        PersonTestData.codes(ADMIN, tenant);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_FIN", false, PayrollPermissions.PIT_VIEW, PayrollPermissions.PIT_UPDATE);
        TestUser cb = FIX.user(tenant, "cb-" + suffix + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser le2Only = FIX.user(tenant, "cb2-" + suffix + "@test.local");
        FIX.assign(le2Only, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);

        UUID pA = PPL.person(tenant, "Nguyễn", "Văn An", LocalDate.of(1990, 1, 1));
        UUID pB = PPL.person(tenant, "Trần", "Thị Bình", LocalDate.of(1991, 1, 1));
        UUID pC = PPL.person(tenant, "Lê", "Văn Chuyển", LocalDate.of(1992, 1, 1));
        UUID pD = PPL.person(tenant, "Phạm", "Văn Đi", LocalDate.of(1993, 1, 1));
        UUID eA = Ids.newId();
        UUID eB = Ids.newId();
        UUID eC = Ids.newId();
        UUID eD = Ids.newId();
        hire(cb, tenant, le, pA, eA, "A-" + suffix);
        hire(cb, tenant, le, pB, eB, "B-" + suffix);
        hire(cb, tenant, le, pC, eC, "C-" + suffix);
        hire(cb, tenant, le, pD, eD, "D-" + suffix);
        hire(cb, tenant, le2, pC, Ids.newId(), "C2-" + suffix); // C also works for LE2 in 2026
        contract(cb, tenant, le, pA, eA, "INDEFINITE", JAN1, null);
        contract(cb, tenant, le, pB, eB, "DEFINITE", LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 15));
        contract(cb, tenant, le, pD, eD, "INDEFINITE", JAN1, null);
        ADMIN.update("""
                update pay.employee_pay_profile set employment_status = 'TERMINATED', end_date = ?
                 where tenant_id = ? and employment_id = ?""", LocalDate.of(2026, 6, 30), tenant, eD);
        assertThat(ADMIN.queryForObject("""
                select contract_end_date from pay.employee_pay_profile where tenant_id = ? and employment_id = ?""",
                LocalDate.class, tenant, eB)).isEqualTo(LocalDate.of(2026, 12, 15));

        // the minimum contract term is a legal parameter (here through the casual-income key)
        mvc.perform(post(BASE + "/evaluate").param("legalEntityId", le.toString()).param("taxYear", "2026")
                        .with(as(cb)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-parameter-missing"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.PIT_CASUAL_MIN_CONTRACT_MONTHS, new BigDecimal("3"));
        mvc.perform(post(BASE + "/evaluate").param("legalEntityId", le.toString()).param("taxYear", "2026")
                        .with(as(le2Only)))
                .andExpect(status().isNotFound());
        mvc.perform(post(BASE + "/evaluate").param("legalEntityId", le.toString()).param("taxYear", "2026")
                        .with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.frozen").value(false))
                .andExpect(jsonPath("$.evaluated").value(4))
                .andExpect(jsonPath("$.eligible").value(1))
                .andExpect(jsonPath("$.notEligible").value(3))
                .andExpect(jsonPath("$.byStatus.PENDING").value(1))
                .andExpect(jsonPath("$.byStatus.NOT_ELIGIBLE").value(3));
        String list = mvc.perform(get(BASE).param("legalEntityId", le.toString()).param("taxYear", "2026")
                        .with(as(cb)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(row(list, eA).get("status")).isEqualTo("PENDING");
        assertThat(row(list, eB).get("reasons")).isEqualTo(List.of("CONTRACT_LT_3M"));
        assertThat(row(list, eC).get("reasons")).isEqualTo(List.of("CONTRACT_UNKNOWN", "OTHER_EMPLOYER_IN_YEAR"));
        assertThat(row(list, eD).get("reasons")).isEqualTo(List.of("NOT_EMPLOYED_AT_FINALISATION"));
        UUID authA = UUID.fromString((String) row(list, eA).get("id"));
        UUID authB = UUID.fromString((String) row(list, eB).get("id"));
        UUID authC = UUID.fromString((String) row(list, eC).get("id"));
        mvc.perform(get(BASE).param("legalEntityId", le.toString()).param("taxYear", "2026")
                        .param("status", "not_eligible").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));

        // ---- the employee on ESS: own eligibility only, step-up and declaration required to authorise
        // a read-only self user (PIT_SELF, e.g. a former employee) sees the status but cannot submit (P20-05)
        TestUser viewer = PPL.userWith(tenant, "SELF", List.of(), PayrollPermissions.PIT_SELF);
        PPL.link(viewer, new PeopleFixtures.Employee(pA, eA, null));
        mvc.perform(get(ESS).param("employmentId", eA.toString()).param("taxYear", "2026").with(as(viewer)))
                .andExpect(status().isOk());
        postJson(viewer, ESS, """
                {"employmentId":"%s","taxYear":2026,"decision":"AUTHORISE","otherIncome":"NONE"}"""
                .formatted(eA))
                .andExpect(status().isForbidden());

        TestUser self = PPL.userWith(tenant, "SELF", List.of(), PayrollPermissions.PIT_SELF,
                PayrollPermissions.PIT_SUBMIT_SELF);
        PPL.link(self, new PeopleFixtures.Employee(pA, eA, null));
        mvc.perform(get(ESS).param("employmentId", eA.toString()).param("taxYear", "2026").with(as(self)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(true))
                .andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(get(ESS).param("employmentId", eB.toString()).param("taxYear", "2026").with(as(self)))
                .andExpect(status().isNotFound());
        // no step-up, a stale one, or a forged client "stepUpRef": refused (the evidence comes from the token only)
        mvc.perform(post(ESS).with(PayslipWorld.ess(self, null, null)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"employmentId":"%s","taxYear":2026,"decision":"AUTHORISE","otherIncome":"NONE",
                                 "stepUpRef":"forged"}""".formatted(eA)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("step-up-required"));
        mvc.perform(post(ESS).with(PayslipWorld.ess(self, "step-up", Instant.now().minusSeconds(3600)))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"employmentId":"%s","taxYear":2026,"decision":"AUTHORISE","otherIncome":"NONE"}"""
                                .formatted(eA)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("step-up-required"));
        postStepUp(self, ESS, """
                {"employmentId":"%s","taxYear":2026,"decision":"AUTHORISE"}""".formatted(eA))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("other-income-declaration-required"));
        // declaring other income makes the employee self-finalise: marked, not authorised
        postStepUp(self, ESS, """
                {"employmentId":"%s","taxYear":2026,"decision":"AUTHORISE","otherIncome":"OTHER"}"""
                .formatted(eA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_ELIGIBLE"))
                .andExpect(jsonPath("$.reasons[0]").value("OTHER_INCOME"))
                .andExpect(jsonPath("$.otherIncomeDeclaration").value("OTHER"));
        postStepUp(self, ESS, """
                {"employmentId":"%s","taxYear":2026,"decision":"AUTHORISE","otherIncome":"CASUAL_WITHHELD_WITHIN_LIMIT"}""".formatted(eA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORISED"))
                .andExpect(jsonPath("$.eligible").value(true))
                .andExpect(jsonPath("$.signedVia").value("ESS"))
                .andExpect(jsonPath("$.signedAt").isNotEmpty());
        assertThat(ADMIN.queryForObject("select step_up_ref from pay.pit_finalisation_auth where tenant_id = ? and id = ?",
                String.class, tenant, authA)).startsWith("acr=step-up;auth_time=");
        mvc.perform(post(ESS + "/withdraw").param("employmentId", eA.toString()).param("taxYear", "2026")
                        .with(as(self)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WITHDRAWN"));
        mvc.perform(post(ESS + "/withdraw").param("employmentId", eA.toString()).param("taxYear", "2026")
                        .with(as(self)))
                .andExpect(status().isConflict());

        // ---- C&B: a paper authorisation, a refusal only when eligible, an override with a note
        postJson(cb, BASE, """
                {"employmentId":"%s","taxYear":2026,"decision":"AUTHORISE","otherIncome":"NONE"}""".formatted(eA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORISED"))
                .andExpect(jsonPath("$.signedVia").value("ADMIN"));
        postJson(cb, BASE, """
                {"employmentId":"%s","taxYear":2026,"decision":"DECLINE"}""".formatted(eB))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("finalisation-not-eligible"));
        postJson(cb, BASE + "/" + authB + "/override", """
                {"override":true,"note":"x"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false)); // CONTRACT_LT_3M cannot be overridden
        postJson(cb, BASE + "/" + authC + "/override", """
                {"override":true}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("override-note-required"));
        postJson(le2Only, BASE + "/" + authC + "/override", """
                {"override":true,"note":"Điều chuyển trong tập đoàn"}""")
                .andExpect(status().isNotFound());
        postJson(cb, BASE + "/" + authC + "/override", """
                {"override":true,"note":"Điều chuyển trong tập đoàn"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(true))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.override").value(true));

        // re-evaluation keeps decisions and overrides
        mvc.perform(post(BASE + "/evaluate").param("legalEntityId", le.toString()).param("taxYear", "2026")
                        .with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.byStatus.AUTHORISED").value(1))
                .andExpect(jsonPath("$.byStatus.PENDING").value(1))
                .andExpect(jsonPath("$.byStatus.NOT_ELIGIBLE").value(2));

        // ---- an approved 05/QTT freezes the authorisations
        ADMIN.update("""
                insert into pay.pit_finalisation (tenant_id, legal_entity_id, le_tax_code, tax_authority_code, tax_year,
                       form_version, status)
                values (?, ?, '0101234567', '10101', 2026, 'test', 'APPROVED')""", tenant, le);
        postJson(cb, BASE + "/" + authA + "/withdraw", "{}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("finalisation-frozen"));
        mvc.perform(post(BASE + "/evaluate").param("legalEntityId", le.toString()).param("taxYear", "2026")
                        .with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.frozen").value(true))
                .andExpect(jsonPath("$.byStatus.AUTHORISED").value(1));
        mvc.perform(get(ESS).param("employmentId", eA.toString()).param("taxYear", "2026").with(as(self)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORISED"));
    }
}

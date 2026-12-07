package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.PersonTestData;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * The employee's own PIT pages on ESS (US-PAY-098, BR-PAY-104): their certificates (cancelled hidden) and the PDF
 * link, the annual income summary with the employer's finalisation once approved, and the dependant deductions
 * applied with the claims behind them; SELF scope only, someone else's is not found.
 */
class PitSelfIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String BASE = "/api/v1/payroll/pit";

    @Autowired
    ApplicationEventPublisher events;

    @BeforeAll
    static void referenceData() {
        PersonTestData.adminUnits(ADMIN);
    }

    ResultActions postJson(TestUser u, String url, String body) throws Exception {
        return mvc.perform(post(url).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void anEmployeeSeesOnlyTheirOwnPitRecords() throws Exception {
        PitCertificateIT.World w = PitCertificateIT.world(mvc, events, "pay-pit-self");
        TestUser cb = w.cb();
        TestUser selfA = PPL.userWith(w.tenant(), "SELF", List.of(), PayrollPermissions.PIT_SELF,
                PayrollPermissions.PIT_VIEW);
        PPL.link(selfA, new PeopleFixtures.Employee(w.a(), w.ea(), null));
        TestUser selfB = PPL.userWith(w.tenant(), "SELF", List.of(), PayrollPermissions.PIT_SELF,
                PayrollPermissions.PIT_VIEW);
        PPL.link(selfB, new PeopleFixtures.Employee(w.b(), w.eb(), null));

        // ---- C&B issues A's certificate (PDF generated) and a January one, cancelled
        String s = body(postJson(cb, BASE + "/certificate-series", """
                {"legalEntityId":"%s","templateCode":"CTT56","symbol":"SE/2027"}""".formatted(w.le()))
                .andExpect(status().isCreated()));
        UUID series = UUID.fromString(JsonPath.read(s, "$.id"));
        String c1 = body(postJson(cb, BASE + "/certificates", """
                {"seriesId":"%s","recipientKind":"EMPLOYEE","employmentId":"%s","taxYear":2027}"""
                .formatted(series, w.ea())).andExpect(status().isCreated()));
        UUID cert = UUID.fromString(JsonPath.read(c1, "$.id"));
        String c2 = body(postJson(cb, BASE + "/certificates", """
                {"seriesId":"%s","recipientKind":"EMPLOYEE","employmentId":"%s","taxYear":2027,
                 "fromMonth":"2027-01-01","toMonth":"2027-01-01"}""".formatted(series, w.ea()))
                .andExpect(status().isCreated()));
        UUID cancelled = UUID.fromString(JsonPath.read(c2, "$.id"));
        postJson(cb, BASE + "/certificates/" + cancelled + "/cancel", "{\"reason\":\"Trùng\"}")
                .andExpect(status().isOk());

        // ---- certificates: own only, cancelled hidden; no PDF yet
        mvc.perform(get(BASE + "/ess/certificates").param("employmentId", w.ea().toString()).with(as(selfA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].number").value("0000001"))
                .andExpect(jsonPath("$[0].pitWithheld").value(1300000))
                .andExpect(jsonPath("$[0].signatureStatus").value("UNSIGNED"));
        mvc.perform(get(BASE + "/ess/certificates").param("employmentId", w.ea().toString()).with(as(selfB)))
                .andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/ess/certificates").param("employmentId", w.eb().toString()).with(as(selfB)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(BASE + "/ess/certificates/" + cert + "/pdf").with(as(selfA)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("certificate-pdf-missing"));
        PitCertificateIT.template(mvc, cb);
        postJson(cb, BASE + "/certificates/" + cert + "/pdf", "{}").andExpect(status().isOk());
        mvc.perform(get(BASE + "/ess/certificates/" + cert + "/pdf").with(as(selfA)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").isNotEmpty());
        mvc.perform(get(BASE + "/ess/certificates/" + cert + "/pdf").with(as(selfB)))
                .andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/ess/certificates/" + cancelled + "/pdf").with(as(selfA)))
                .andExpect(status().isNotFound());
        // C&B without SELF: the ESS pages are not theirs
        mvc.perform(get(BASE + "/ess/certificates").param("employmentId", w.ea().toString()).with(as(cb)))
                .andExpect(status().isForbidden());

        // ---- the annual income summary (two frozen months), no finalisation yet
        mvc.perform(get(BASE + "/ess/income-summary").param("employmentId", w.ea().toString())
                        .param("taxYear", "2027").with(as(selfA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statement.months.length()").value(2))
                .andExpect(jsonPath("$.statement.taxable").value(40000000))
                .andExpect(jsonPath("$.statement.insurance").value(4200000))
                .andExpect(jsonPath("$.statement.familyDeduction").value(30800000))
                .andExpect(jsonPath("$.statement.pit").value(1300000))
                .andExpect(jsonPath("$.finalisation").doesNotExist());
        mvc.perform(get(BASE + "/ess/income-summary").param("employmentId", w.ea().toString())
                .param("taxYear", "2027").with(as(selfB))).andExpect(status().isNotFound());

        // the employer finalised for A (approved): refund shown
        UUID fin = ADMIN.queryForObject("""
                insert into pay.pit_finalisation (tenant_id, legal_entity_id, le_tax_code, tax_authority_code, tax_year,
                       status, approved_at)
                values (?, ?, '0101234567', '10100', 2027, 'APPROVED', now()) returning id""", UUID.class,
                w.tenant(), w.le());
        ADMIN.update("""
                insert into pay.pit_finalisation_line (tenant_id, finalisation_id, annex_code, employment_id, person_id,
                       is_authorised, taxable_income_amount, pit_due_amount, pit_withheld_amount, pit_refund_amount,
                       pit_payable_amount, adjustment_status)
                values (?, ?, '05_1', ?, ?, true, 40000000, 1000000, 1300000, 300000, 0, 'PENDING')""",
                w.tenant(), fin, w.ea(), w.a());
        mvc.perform(get(BASE + "/ess/income-summary").param("employmentId", w.ea().toString())
                        .param("taxYear", "2027").with(as(selfA)))
                .andExpect(jsonPath("$.finalisation.authorised").value(true))
                .andExpect(jsonPath("$.finalisation.pitDue").value(1000000))
                .andExpect(jsonPath("$.finalisation.refund").value(300000))
                .andExpect(jsonPath("$.finalisation.adjustmentStatus").value("PENDING"));

        // ---- the dependant deductions applied, with the registered claim
        ADMIN.update("""
                insert into pay.ext_hr_dependant_claim (tenant_id, dependant_id, employment_id, person_id, from_month,
                       to_month, relationship_code)
                values (?, ?, ?, ?, '2026-06-01', null, 'CHILD')""", w.tenant(), Ids.newId(), w.ea(), w.a());
        mvc.perform(get(BASE + "/ess/dependant-deductions").param("employmentId", w.ea().toString())
                        .param("taxYear", "2027").with(as(selfA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.months.length()").value(2))
                .andExpect(jsonPath("$.months[0].taxMonth").value("2027-01-01"))
                .andExpect(jsonPath("$.months[0].familyApplied").value(true))
                .andExpect(jsonPath("$.months[0].dependants").value(1))
                .andExpect(jsonPath("$.months[0].dependantDeduction").value(4400000))
                .andExpect(jsonPath("$.selfDeduction").value(22000000))
                .andExpect(jsonPath("$.dependantDeduction").value(8800000))
                .andExpect(jsonPath("$.claims.length()").value(1))
                .andExpect(jsonPath("$.claims[0].relationshipCode").value("CHILD"))
                .andExpect(jsonPath("$.claims[0].fromMonth").value("2026-06-01"));
        mvc.perform(get(BASE + "/ess/dependant-deductions").param("employmentId", w.eb().toString())
                        .param("taxYear", "2027").with(as(selfB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.months[0].dependants").value(0))
                .andExpect(jsonPath("$.claims.length()").value(0));
        mvc.perform(get(BASE + "/ess/dependant-deductions").param("employmentId", w.ea().toString())
                .param("taxYear", "2027").with(as(selfB))).andExpect(status().isNotFound());
    }
}

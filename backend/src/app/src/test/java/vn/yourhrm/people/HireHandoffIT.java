package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * P2C (BR-PPL-050..053, GAP-019): People consumes {@code rec.CandidateHired} by contract into {@code hr.hire_handoff}
 * (idempotent, no P3 stored), applies {@code rec.HireAmended} before processing, and HR accepts the hand-off into a
 * PRE_HIRE employment with source REC_HANDOFF and {@code rec_hire_id} ({@code people.HireHandoffProcessed}
 * ACCEPTED) or rejects it (REJECTED). {@code rec.HireWithdrawn} closes an open hand-off.
 */
class HireHandoffIT extends EmploymentTestSupport {

    @Autowired
    List<BusConsumer> consumers;

    BusConsumer consumer() {
        return consumers.stream().filter(c -> c.name().equals("people.RecHireHandoff")).findFirst().orElseThrow();
    }

    void deliver(World w, UUID eventId, String type, String payload) throws Exception {
        TenantContext.callWith(new TenantContext(w.tenant(), null, null, "bus", null), () -> {
            consumer().handle(new BusEvent(eventId, type, 1, "rec", w.tenant(), w.le(), "hire_handoff", null,
                    Instant.now(), null, null, false, false, payload));
            return null;
        });
    }

    static String candidateHired(World w, UUID hireId, LocalDate start) {
        return """
                {"tenantId":"%s","legalEntityId":"%s","hireId":"%s","applicationId":"%s","candidateId":"%s",
                 "offerId":"%s","offerVersion":1,"requisitionId":null,"matchedPersonId":null,"matchedEmploymentId":null,
                 "person":{"familyName":"Phạm","middleName":"Thị","givenName":"Hoa","fullName":"Phạm Thị Hoa",
                           "birthDate":"1996-04-03","genderCode":"F","nationalityCode":"VN"},
                 "assignment":{"orgUnitId":"%s","positionId":null,"jobTitleId":null,"gradeId":null,"jobLevelCode":null,
                               "workLocationId":"%s","managerEmploymentId":"%s","employmentType":"FULL_TIME","fte":1,
                               "startDate":"%s","contractTypeCode":"INDEFINITE","contractTermMonths":null,
                               "probationDays":null,"probationEndDate":null},
                 "workPermitRequired":false,"workPermitStatusCode":null,"hrOverrideReason":null,
                 "context":{"sourceChannel":"CAREER_SITE"},"availableGroups":["PERSON_P3","COMPENSATION"],
                 "consentRefIds":[]}"""
                .formatted(w.tenant(), w.le(), hireId, Ids.newId(), Ids.newId(), Ids.newId(), w.unit().id(),
                        w.location(), w.manager().employmentId(), start);
    }

    @Test
    void aCandidateHiredIsRecordedOnceAmendedAndAcceptedIntoAPreHire() throws Exception {
        World w = employmentWorld("rec-handoff");
        PersonTestData.codes(ADMIN, w.tenant());
        UUID hireId = Ids.newId();
        UUID event = Ids.newId();
        LocalDate start = TODAY.plusDays(20);
        deliver(w, event, "rec.CandidateHired", candidateHired(w, hireId, start));
        deliver(w, event, "rec.CandidateHired", candidateHired(w, hireId, start));
        deliver(w, Ids.newId(), "rec.CandidateHired", candidateHired(w, hireId, start));
        assertThat(count("select count(*) from hr.hire_handoff where id = ?", hireId)).isEqualTo(1);

        // an amendment before processing moves the start date
        LocalDate moved = start.plusDays(5);
        deliver(w, Ids.newId(), "rec.HireAmended", """
                {"hireId":"%s","amendSeq":1,"offerVersion":2,"changedGroups":["START_DATE"],
                 "assignment":{"orgUnitId":"%s","workLocationId":"%s","managerEmploymentId":"%s","fte":1,
                               "startDate":"%s","contractTypeCode":"INDEFINITE"}}"""
                .formatted(hireId, w.unit().id(), w.location(), w.manager().employmentId(), moved));

        mvc.perform(get("/api/v1/people/hire-handoffs").param("status", "RECEIVED").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].fullName").value("Phạm Thị Hoa"))
                .andExpect(jsonPath("$[0].startDate").value(moved.toString()))
                .andExpect(jsonPath("$[0].offerVersion").value(2));

        // HR accepts; no Recruitment package exists for this hire id, so HR gives the CCCD and the salary
        var r = postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/accept", """
                {"nationalIdType":"CCCD","nationalId":"001196000301",
                 "salary":{"payBasis":"GROSS","baseSalaryAmount":12000000,"siSalaryAmount":12000000},
                 "signatoryName":"Giám đốc","signatoryTitle":"Giám đốc"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.handoff.status").value("PROCESSED"))
                .andExpect(jsonPath("$.hire.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.packagePulled").value(false));
        UUID employment = UUID.fromString(read(r, "$.hire.employmentId"));
        assertThat(ADMIN.queryForObject("select source || ':' || rec_hire_id from hr.employment where id = ?",
                String.class, employment)).isEqualTo("REC_HANDOFF:" + hireId);
        assertThat(ADMIN.queryForObject("select hire_date from hr.employment where id = ?", LocalDate.class,
                employment)).isEqualTo(moved);
        assertThat(ADMIN.queryForObject("select p.source from hr.person p join hr.employment e on e.person_id = p.id "
                + "where e.id = ?", String.class, employment)).isEqualTo("REC_HANDOFF");
        List<String> processed = events(w.tenant(), "people.HireHandoffProcessed");
        assertThat(processed).hasSize(1);
        assertThat((String) JsonPath.read(processed.getFirst(), "$.status")).isEqualTo("ACCEPTED");
        assertThat((String) JsonPath.read(processed.getFirst(), "$.employmentId")).isEqualTo(employment.toString());
        assertThat(processed.getFirst()).doesNotContain("001196000301");

        // a second accept is refused; a withdrawal after processing only flags the hand-off for HR
        postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/accept", "{}")
                .andExpect(status().isConflict());
        deliver(w, Ids.newId(), "rec.HireWithdrawn", """
                {"hireId":"%s","employmentId":"%s","reasonCode":"CANDIDATE_DECLINED"}""".formatted(hireId, employment));
        assertThat(ADMIN.queryForObject("select status || ':' || needs_review from hr.hire_handoff where id = ?",
                String.class, hireId)).isEqualTo("PROCESSED:true");
    }

    @Test
    void hrRejectsAHandOffAndAWithdrawnOneCannotBeAccepted() throws Exception {
        World w = employmentWorld("rec-handoff-reject");
        UUID rejected = Ids.newId();
        deliver(w, Ids.newId(), "rec.CandidateHired", candidateHired(w, rejected, TODAY.plusDays(10)));
        postJson(w.hr(), "/api/v1/people/hire-handoffs/" + rejected + "/reject",
                "{\"reasonCode\":\"DUPLICATE_PERSON\",\"reason\":\"Đã có hồ sơ\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
        List<String> processed = events(w.tenant(), "people.HireHandoffProcessed");
        assertThat(processed).hasSize(1);
        assertThat((String) JsonPath.read(processed.getFirst(), "$.status")).isEqualTo("REJECTED");
        assertThat((String) JsonPath.read(processed.getFirst(), "$.reasonCode")).isEqualTo("DUPLICATE_PERSON");

        UUID withdrawn = Ids.newId();
        deliver(w, Ids.newId(), "rec.CandidateHired", candidateHired(w, withdrawn, TODAY.plusDays(10)));
        deliver(w, Ids.newId(), "rec.HireWithdrawn",
                "{\"hireId\":\"%s\",\"reasonCode\":\"OFFER_RESCINDED\"}".formatted(withdrawn));
        postJson(w.hr(), "/api/v1/people/hire-handoffs/" + withdrawn + "/accept", "{}")
                .andExpect(status().isConflict());
        // another tenant sees nothing
        World other = employmentWorld("rec-handoff-other");
        mvc.perform(get("/api/v1/people/hire-handoffs").with(as(other.hr())))
                .andExpect(jsonPath("$", hasSize(0)));
    }
}

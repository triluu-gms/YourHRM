package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;

/**
 * D-rec-r2-dev2-05 (interim while the SaaS calendar connector has no delete API): anonymising a candidate lists the
 * Google / M365 events created for the candidate's interviews in the "retained" part of the result, one by one in
 * {@code calendarEvents}, with no candidate PII; the references survive the anonymisation so the DPO can look them up
 * again; the development stub's reference is not an external event.
 */
class CandidateCalendarLeftoversIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);

    @Test
    void externalCalendarEventsAreListedAndSurviveAnonymisation() throws Exception {
        HiringFixtures.World w = rec.world("rec-cal-left", RecruitmentPermissions.PRIVACY_VIEW,
                RecruitmentPermissions.PRIVACY_UPDATE);
        HiringFixtures.Hiring h = rec.accepted(w, "Lý Thị Mai");
        UUID scheduled = interview(w, h.application(), "SCHEDULED", "{\"google\":\"g-evt-123\",\"m365\":\"AAMk-456\"}");
        UUID cancelled = interview(w, h.application(), "CANCELLED", "{\"google\":\"g-evt-old\"}");
        interview(w, h.application(), "COMPLETED", "{\"stub\":\"rec-interview-local\"}");

        mvc.perform(get(BASE + "/candidates/" + h.candidate() + "/privacy/leftovers").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.candidateStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.calendarEvents.length()").value(3));

        mvc.perform(post(BASE + "/candidates/" + h.candidate() + "/anonymise").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.retained[?(@ =~ /external calendar event x3.*/)]").isNotEmpty())
                .andExpect(jsonPath("$.calendarEvents.length()").value(3))
                .andExpect(jsonPath("$.calendarEvents[?(@.provider == 'stub')]").isEmpty())
                .andExpect(jsonPath("$.calendarEvents[?(@.externalEventId == 'g-evt-123')].interviewId")
                        .value(scheduled.toString()))
                .andExpect(jsonPath("$.calendarEvents[?(@.externalEventId == 'AAMk-456')].provider").value("m365"))
                .andExpect(jsonPath("$.calendarEvents[?(@.externalEventId == 'g-evt-old')].interviewStatus")
                        .value("CANCELLED"))
                .andExpect(jsonPath("$.calendarEvents[?(@.externalEventId == 'g-evt-old')].interviewId")
                        .value(cancelled.toString()))
                .andExpect(jsonPath("$.calendarEvents[0].scheduledStartAt").isNotEmpty())
                .andExpect(jsonPath("$.calendarEvents[0]", Matchers.not(Matchers.hasKey("candidateName"))));

        // the references are kept (no PII) and can be looked up again after the anonymisation
        assertThat(ADMIN.queryForObject("""
                select calendar_event_refs ->> 'google' from rec.interview where tenant_id = ? and id = ?""",
                String.class, w.tenant(), scheduled)).isEqualTo("g-evt-123");
        mvc.perform(get(BASE + "/candidates/" + h.candidate() + "/privacy/leftovers").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.candidateStatus").value("ANONYMISED"))
                .andExpect(jsonPath("$.calendarEvents.length()").value(3));
        assertThat(ADMIN.queryForObject("""
                select change ->> 'calendarEvents' from audit.audit_event where tenant_id = ?
                   and action = 'ANONYMISE' and object_id = ?""", String.class, w.tenant(), h.candidate()))
                .isEqualTo("3");
    }

    @Test
    void noExternalEventsGiveAnEmptyList() throws Exception {
        HiringFixtures.World w = rec.world("rec-cal-none", RecruitmentPermissions.PRIVACY_VIEW,
                RecruitmentPermissions.PRIVACY_UPDATE);
        HiringFixtures.Hiring h = rec.accepted(w, "Đỗ Văn Nam");
        interview(w, h.application(), "COMPLETED", "{}");

        mvc.perform(post(BASE + "/candidates/" + h.candidate() + "/anonymise").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.calendarEvents").isEmpty())
                .andExpect(jsonPath("$.retained[?(@ =~ /external calendar event.*/)]").isEmpty());
        mvc.perform(get(BASE + "/candidates/" + UUID.randomUUID() + "/privacy/leftovers").with(as(w.hr())))
                .andExpect(status().isNotFound());
    }

    UUID interview(HiringFixtures.World w, UUID application, String status, String refs) {
        UUID id = UUID.randomUUID();
        ADMIN.update("""
                insert into rec.interview (tenant_id, id, application_id, interview_type, scheduled_start_at,
                       scheduled_end_at, calendar_event_refs, status)
                values (?, ?, ?, 'VIDEO', now() + interval '2 days', now() + interval '2 days' + interval '1 hour',
                        cast(? as jsonb), ?)""", w.tenant(), id, application, refs, status);
        return id;
    }
}

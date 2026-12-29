package vn.yourhrm.recruitment.selection;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/** R-07 offer analytics and R-08 interviewer activity, limited to the caller's org units. */
class SelectionReportIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment/reports";

    /** A sent offer version of {@code app} (admin SQL: the report reads only stored outcomes). */
    UUID offer(SelectionWorld w, SelectionWorld.App app, int version, UUID previous, String status, String basis,
            boolean oob, String compa, String reason) {
        UUID id = Ids.newId();
        boolean answered = Set.of("ACCEPTED", "RENEGED", "DECLINED", "CHANGE_REQUESTED", "SUPERSEDED").contains(status);
        w.admin.update("""
                insert into rec.offer (tenant_id, id, application_id, offer_version, previous_offer_id, legal_entity_id,
                       org_unit_id, start_date, contract_type_code, salary_basis, base_salary_amount, agreed_net_amount,
                       compa_ratio, is_out_of_band, out_of_band_justification, sim_legal_pack_id, sim_override_version,
                       simulated_at, status, expires_on, sent_at, responded_at, decline_reason_code, superseded_by)
                select ?, ?, ?, ?, ?, ?, r.org_unit_id, current_date + 30, 'INDEFINITE', ?, 20000000,
                       case when ? = 'NET' then 17000000 end, cast(? as numeric), ?, case when ? then 'hiếm' end,
                       gen_random_uuid(), 0, now(), ?,
                       case when ? = 'EXPIRED' then current_date - 3 else current_date + 5 end,
                       now() - interval '5 days', case when ? then now() - interval '1 day' end, ?, null
                  from rec.requisition r where r.id = ?""",
                w.tenant, id, app.application(), version, previous, w.le, basis, basis, compa, oob, oob, status,
                status, answered, reason, app.requisition());
        return id;
    }

    UUID interview(SelectionWorld w, SelectionWorld.App app) {
        UUID id = Ids.newId();
        w.admin.update("""
                insert into rec.interview (tenant_id, id, application_id, round_no, interview_type, scheduled_start_at,
                       scheduled_end_at, scorecard_due_at, status)
                values (?, ?, ?, 1, 'ONSITE', now() - interval '3 days', now() - interval '3 days' + interval '1 hour',
                        now() - interval '2 days', 'COMPLETED')""", w.tenant, id, app.application());
        return id;
    }

    void panel(SelectionWorld w, UUID interview, TestUser u, String role, String submittedAfterDue) {
        UUID p = Ids.newId();
        w.admin.update("""
                insert into rec.interview_panel (tenant_id, id, interview_id, user_account_id, panel_role)
                values (?, ?, ?, ?, ?)""", w.tenant, p, interview, u.userId(), role);
        if (submittedAfterDue != null) {
            w.admin.update("""
                    insert into rec.scorecard (tenant_id, id, interview_id, interview_panel_id, overall_recommendation,
                           status, submitted_at)
                    select ?, ?, ?, ?, 'YES', 'SUBMITTED', i.scorecard_due_at + cast(? as interval)
                      from rec.interview i where i.id = ?""",
                    w.tenant, Ids.newId(), interview, p, submittedAfterDue, interview);
        }
    }

    /** D-rec-r2-dev3-01: a reneged offer counts in R-07 on the date it was reneged, not on the acceptance. */
    @Test
    void renegedOffersCountOnTheRenegingDate() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-rp2");
        SelectionWorld.App accepted = w.application();
        SelectionWorld.App legacy = w.application();
        // accepted about 200 days ago, reneged yesterday
        UUID late = offer(w, accepted, 1, null, "RENEGED", "GROSS", false, "1.0", "COUNTER_OFFER");
        ADMIN.update("""
                update rec.offer set sent_at = now() - interval '210 days', responded_at = now() - interval '200 days',
                       reneged_at = now() - interval '1 day' where id = ?""", late);
        // reneged before the column existed (reneged_at NULL): falls back to the answer date (yesterday)
        offer(w, legacy, 1, null, "RENEGED", "GROSS", false, "1.0", "COUNTER_OFFER");
        LocalDate today = LocalDate.now(BusinessClock.VIETNAM);

        mvc.perform(get(BASE + "/offer-analytics").param("from", today.minusDays(30).toString())
                .param("to", today.toString()).with(as(w.recruiter))).andExpect(status().isOk())
                .andExpect(jsonPath("$.applicationsDecided").value(2))
                .andExpect(jsonPath("$.applicationsReneged").value(2))
                .andExpect(jsonPath("$.outcomesByApplication.RENEGED").value(2))
                .andExpect(jsonPath("$.renegedRate").value(1.0));
        // the period of the acceptance no longer holds the reneged offer
        mvc.perform(get(BASE + "/offer-analytics").param("from", today.minusDays(230).toString())
                .param("to", today.minusDays(150).toString()).with(as(w.recruiter))).andExpect(status().isOk())
                .andExpect(jsonPath("$.applicationsDecided").value(0))
                .andExpect(jsonPath("$.outcomesByApplication.RENEGED").doesNotExist());
    }

    @Test
    void offerAnalyticsAndInterviewerActivity() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-rp1");
        SelectionWorld.App a1 = w.application();
        SelectionWorld.App a2 = w.application();
        SelectionWorld.App a3 = w.application();
        SelectionWorld.App a4 = w.application();
        SelectionWorld.App a5 = w.application();
        SelectionWorld.App other = w.application(w.otherUnit, 1, null, "1990-01-01");
        // a1 negotiated: version 1 superseded, version 2 accepted (one application, counted once)
        UUID v1 = offer(w, a1, 1, null, "CHANGE_REQUESTED", "GROSS", false, "1.05", null);
        UUID v2 = offer(w, a1, 2, v1, "ACCEPTED", "GROSS", false, "1.05", null);
        ADMIN.update("update rec.offer set status = 'SUPERSEDED', superseded_by = ? where id = ?", v2, v1);
        offer(w, a2, 1, null, "DECLINED", "NET", true, "1.25", "SALARY");
        offer(w, a3, 1, null, "EXPIRED", "GROSS", false, "0.85", null);
        offer(w, a4, 1, null, "RENEGED", "GROSS", false, "0.95", "COUNTER_OFFER");
        // a5 asked for a change and has no outcome yet: not counted
        offer(w, a5, 1, null, "CHANGE_REQUESTED", "GROSS", false, null, null);
        offer(w, other, 1, null, "ACCEPTED", "GROSS", false, "0.95", null);

        // whole tenant: seven versions sent; five applications decided, three accepted (one reneged)
        mvc.perform(get(BASE + "/offer-analytics").with(as(w.recruiter))).andExpect(status().isOk())
                .andExpect(jsonPath("$.sent").value(7)).andExpect(jsonPath("$.applicationsDecided").value(5))
                .andExpect(jsonPath("$.applicationsAccepted").value(3)).andExpect(jsonPath("$.acceptanceRate").value(0.6))
                .andExpect(jsonPath("$.renegedRate").value(0.3333))
                .andExpect(jsonPath("$.net").value(1)).andExpect(jsonPath("$.outOfBand").value(1));
        // one org unit: six versions; a1 accepted, a2 declined, a3 expired, a4 reneged -> (1 + 1) / 4
        TestUser unitLead = w.user("lead", "ORG_UNIT", List.of(w.unit.id()),
                RecruitmentPermissions.SELECTION_REPORT_VIEW);
        mvc.perform(get(BASE + "/offer-analytics").with(as(unitLead))).andExpect(status().isOk())
                .andExpect(jsonPath("$.sent").value(6)).andExpect(jsonPath("$.applicationsDecided").value(4))
                .andExpect(jsonPath("$.acceptanceRate").value(0.5))
                .andExpect(jsonPath("$.applicationsReneged").value(1)).andExpect(jsonPath("$.renegedRate").value(0.5))
                .andExpect(jsonPath("$.outcomesByApplication.ACCEPTED").value(1))
                .andExpect(jsonPath("$.outcomesByApplication.SUPERSEDED").doesNotExist())
                .andExpect(jsonPath("$.outcomesByApplication.CHANGE_REQUESTED").doesNotExist())
                .andExpect(jsonPath("$.declineReasons.SALARY").value(1))
                .andExpect(jsonPath("$.compaRatio['1-1.1']").value(2))
                .andExpect(jsonPath("$.compaRatio['>=1.2']").value(1))
                .andExpect(jsonPath("$.compaRatio['0.8-0.9']").value(1))
                .andExpect(jsonPath("$.byStatus.EXPIRED").value(1));
        // a period that ended before the outcomes: nothing decided, no rate
        mvc.perform(get(BASE + "/offer-analytics").param("from", "2020-01-01").param("to", "2020-12-31")
                .with(as(unitLead))).andExpect(status().isOk()).andExpect(jsonPath("$.applicationsDecided").value(0))
                .andExpect(jsonPath("$.acceptanceRate").doesNotExist());
        mvc.perform(get(BASE + "/offer-analytics").param("from", "2026-12-31").param("to", "2026-01-01")
                .with(as(unitLead))).andExpect(status().isUnprocessableEntity());

        // R-08: one on time, one late, one missing, the observer is not expected to score
        TestUser ann = w.employee("ann");
        TestUser bob = w.employee("bob");
        TestUser obs = w.employee("obs");
        UUID i1 = interview(w, a1);
        panel(w, i1, ann, "LEAD", "-1 hour");
        panel(w, i1, bob, "INTERVIEWER", "5 hours");
        panel(w, i1, obs, "OBSERVER", null);
        UUID i2 = interview(w, a2);
        panel(w, i2, bob, "INTERVIEWER", null);
        mvc.perform(get(BASE + "/interviewer-activity").with(as(unitLead))).andExpect(status().isOk())
                .andExpect(jsonPath("$.interviews").value(2)).andExpect(jsonPath("$.scorecardsExpected").value(3))
                .andExpect(jsonPath("$.onTime").value(1)).andExpect(jsonPath("$.slaCompliance").value(0.3333))
                .andExpect(jsonPath("$.interviewers[0].name").value("Nhân viên bob"))
                .andExpect(jsonPath("$.interviewers[0].interviews").value(2))
                .andExpect(jsonPath("$.interviewers[0].late").value(1))
                .andExpect(jsonPath("$.interviewers[0].missing").value(1));
        TestUser outsider = w.user("out", "ORG_UNIT", List.of(w.otherUnit.id()),
                RecruitmentPermissions.SELECTION_REPORT_VIEW);
        mvc.perform(get(BASE + "/interviewer-activity").with(as(outsider))).andExpect(status().isOk())
                .andExpect(jsonPath("$.interviews").value(0));
        mvc.perform(get(BASE + "/interviewer-activity").with(as(w.employee("nobody")))).andExpect(status().isForbidden());
    }
}

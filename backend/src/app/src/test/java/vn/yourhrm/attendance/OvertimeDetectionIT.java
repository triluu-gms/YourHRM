package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Overtime detected from punches under an OT_DETECTION policy (BR-ATT-043, 083). */
class OvertimeDetectionIT extends PolicyOvertimeP2Support {

    @org.springframework.beans.factory.annotation.Autowired
    vn.yourhrm.attendance.internal.application.overtime.OvertimeDetection detection;

    static List<Map<String, Object>> requests(Emp e) {
        return ADMIN.queryForList("""
                select id, source, status, planned_minutes, consent_method,
                       to_char(planned_start_at at time zone 'Asia/Ho_Chi_Minh', 'HH24:MI') as start_at
                  from att.overtime_request where employment_id = ? and status <> 'CANCELLED'
                 order by work_date, planned_start_at""", e.employment());
    }

    static String summary(Emp e) {
        return requests(e).stream().map(r -> r.get("source") + "/" + r.get("status") + "/" + r.get("start_at") + "/"
                + r.get("planned_minutes")).collect(Collectors.joining(" "));
    }

    static String paid(Emp e) {
        return ADMIN.queryForList("""
                select ot_category, approved_minutes, actual_minutes, paid_minutes from att.overtime_result
                 where employment_id = ? order by work_date, ot_category""", e.employment()).stream()
                .map(r -> r.get("ot_category") + ":" + r.get("approved_minutes") + "/" + r.get("actual_minutes") + "/"
                        + r.get("paid_minutes"))
                .collect(Collectors.joining(" "));
    }

    @Test
    void confirmAndAutoPoliciesTurnPresenceIntoDetectedRequests() throws Exception {
        World w = world("att-ot-detect");
        Emp a = employee(w);
        Emp b = employee(w);
        LocalDate tue = MON.plusDays(1);
        LocalDate wed = MON.plusDays(2);

        // pre-approval only (no policy): presence after the shift is never a request
        punch(w, a, MON, "08:00", "IN");
        punch(w, a, MON, "19:10", "OUT");
        recompute(w, a, MON, MON).andExpect(status().isOk());
        assertThat(requests(a)).isEmpty();

        UUID confirm = policySet(w, "OT_DETECTION", "CONFIRM", """
                {"mode":"CONFIRM","minBlockMin":30,"roundingMin":15}""");
        assign(w, "OT_DETECTION", confirm, "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\"",
                "2026-01-01", null).andExpect(status().isCreated());
        UUID auto = policySet(w, "OT_DETECTION", "AUTO60", """
                {"mode":"AUTO","minBlockMin":30,"roundingMin":15,"autoApproveMaxMin":60}""");
        // Dev3 ta-p2-r2 (D-ta-dev3-04): AUTO needs the legal entity's collective overtime agreement
        assign(w, "OT_DETECTION", auto, "\"targetType\":\"EMPLOYMENT\",\"employmentId\":\"" + b.employment() + "\"",
                "2026-01-01", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ot-agreement-required"));
        otAgreement(w, w.le(), "2026-01-01", null).andExpect(status().isCreated());
        assign(w, "OT_DETECTION", auto, "\"targetType\":\"EMPLOYMENT\",\"employmentId\":\"" + b.employment() + "\"",
                "2026-01-01", null).andExpect(status().isCreated());

        // CONFIRM: 17:00-19:10 = 130 min -> a DETECTED draft of 120 min (rounded down to 15) to confirm
        punch(w, a, MON, "19:11", "OUT"); // a new punch changes the day's inputs
        recompute(w, a, MON, MON).andExpect(status().isOk());
        assertThat(summary(a)).isEqualTo("DETECTED/DRAFT/17:00/120");
        mvc.perform(get(BASE + "/employments/" + a.employment() + "/overtime-detections").with(as(w.admin()))
                        .param("from", MON.toString()).param("to", MON.toString()))
                .andExpect(jsonPath("$[0].mode").value("CONFIRM"))
                .andExpect(jsonPath("$[0].uncoveredMin").value(131))
                .andExpect(jsonPath("$[0].countedMin").value(120))
                .andExpect(jsonPath("$[0].pendingConfirmMin").value(120));
        // recalculating the unchanged day keeps the same draft
        UUID draft = (UUID) requests(a).getFirst().get("id");
        java.time.Instant s0 = MON.atTime(17, 0).atZone(VN).toInstant();
        vn.yourhrm.shared.common.tenancy.TenantContext.runWith(ctx(w), () -> detection.recordActual(a.employment(),
                MON, List.of(new vn.yourhrm.attendance.internal.application.timesheet.ActualOvertimeSink.Interval(s0,
                        s0.plusSeconds(131 * 60)))));
        assertThat(requests(a)).extracting(r -> r.get("id")).containsExactly(draft);

        // HR records the paper consent and submits; the manager approves; paid = min(approved, actual)
        postJson(w.admin(), "/overtime-requests/" + draft + "/consent", "{\"consentMethod\":\"PAPER\"}")
                .andExpect(status().isOk());
        postJson(w.admin(), "/overtime-requests/" + draft + "/submit", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.request.source").value("DETECTED"));
        decide(w.manager(), draft, "APPROVE");
        assertThat(paid(a)).isEqualTo("OT-WD:120/131/120");

        // AUTO up to 60 min: 17:00-19:00 -> 60 min approved at once, 60 min left as a draft to confirm
        punch(w, b, tue, "08:00", "IN");
        punch(w, b, tue, "19:00", "OUT");
        recompute(w, b, tue, tue).andExpect(status().isOk());
        assertThat(summary(b)).isEqualTo("DETECTED/APPROVED/17:00/60 DETECTED/DRAFT/18:00/60");
        assertThat(requests(b).getFirst()).containsEntry("consent_method", "AUTO_DETECTED");
        assertThat(paid(b)).isEqualTo("OT-WD:60/120/60");
        assertThat(ADMIN.queryForObject("""
                select approved_min from att.ot_cap_ledger where employment_id = ? and period_kind = 'MONTH'""",
                Integer.class, b.employment())).isEqualTo(60);

        // a piece shorter than the minimum block is ignored
        punch(w, b, wed, "08:00", "IN");
        punch(w, b, wed, "17:20", "OUT");
        recompute(w, b, wed, wed).andExpect(status().isOk());
        assertThat(summary(b)).doesNotContain("DETECTED/DRAFT/17:00/15");
        assertThat(requests(b)).hasSize(2);
    }

    // Dev3 ta-p2-r2 (D-ta-dev3-04)
    @Test
    void autoModeNeedsACollectiveOvertimeAgreement() throws Exception {
        World w = world("att-ot-agreement");
        Emp e = employee(w);
        UUID auto = policySet(w, "OT_DETECTION", "AUTO120", """
                {"mode":"AUTO","minBlockMin":30,"roundingMin":15,"autoApproveMaxMin":120}""");
        UUID confirm = policySet(w, "OT_DETECTION", "CONF", """
                {"mode":"CONFIRM","minBlockMin":30,"roundingMin":15}""");

        // the agreement needs its signed file, of the right type and legal entity
        postJson(w.admin(), "/legal-entities/" + w.le() + "/ot-agreements",
                "{\"referenceNo\":\"TT-01\",\"validFrom\":\"2026-01-01\"}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ot-agreement-document-required"));
        UUID otherLeFile = agreementFile(w, w.le2());
        postJson(w.admin(), "/legal-entities/" + w.le() + "/ot-agreements",
                "{\"referenceNo\":\"TT-01\",\"documentId\":\"" + otherLeFile + "\",\"validFrom\":\"2026-01-01\"}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("invalid-ot-agreement-document"));

        // no agreement: AUTO refused for the legal entity; a tenant-wide AUTO is never accepted
        assign(w, "OT_DETECTION", auto, "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\"",
                "2026-01-01", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ot-agreement-required"));
        assign(w, "OT_DETECTION", auto, "\"targetType\":\"TENANT\"", "2026-01-01", null)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ot-auto-needs-legal-entity"));
        // a CONFIRM set already assigned cannot be switched to AUTO either
        assign(w, "OT_DETECTION", confirm, "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le2() + "\"",
                "2026-01-01", null).andExpect(status().isCreated());
        putJson(w.admin(), "/policy-sets/" + confirm, """
                {"rules":{"mode":"AUTO","minBlockMin":30,"roundingMin":15,"autoApproveMaxMin":60}}""")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ot-agreement-required"));

        // agreement in force from 2026-01-01, ended the day before MON: one agreement per LE at a date
        UUID agreement = id(otAgreement(w, w.le(), "2026-01-01", null).andExpect(status().isCreated()), "$.id");
        otAgreement(w, w.le(), "2026-02-01", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ot-agreement-overlap"));
        mvc.perform(get(BASE + "/legal-entities/" + w.le() + "/ot-agreements").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].referenceNo").value("TT-LTG-01/2026"));
        assign(w, "OT_DETECTION", auto, "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\"",
                "2026-01-01", null).andExpect(status().isCreated());
        postJson(w.admin(), "/ot-agreements/" + agreement + "/end", "{\"validTo\":\"" + MON + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.validTo").value(MON.toString()));

        // on MON the agreement no longer covers the day: AUTO acts as CONFIRM (draft, consent asked)
        punch(w, e, MON, "08:00", "IN");
        punch(w, e, MON, "18:00", "OUT");
        recompute(w, e, MON, MON).andExpect(status().isOk());
        assertThat(summary(e)).isEqualTo("DETECTED/DRAFT/17:00/60");
    }
}

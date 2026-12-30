package vn.yourhrm.recruitment.candidates;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.yourhrm.shared.common.id.Ids;

/** Rows of other Recruitment slices (Dev1 requisitions / openings) inserted by admin SQL for the Dev2 tests. */
final class RecFixtures {

    private RecFixtures() {
    }

    static UUID requisition(JdbcTemplate admin, UUID tenant, UUID legalEntity, UUID orgUnit, String hiringTeamJson) {
        UUID id = Ids.newId();
        admin.update("""
                insert into rec.requisition (tenant_id, id, code, legal_entity_id, org_unit_id, reason, status,
                       hiring_team)
                values (?, ?, ?, ?, ?, 'NEW', 'APPROVED', cast(? as jsonb))""",
                tenant, id, "REQ-" + id.toString().substring(24), legalEntity, orgUnit,
                hiringTeamJson == null ? "[]" : hiringTeamJson);
        return id;
    }

    static UUID opening(JdbcTemplate admin, UUID tenant, UUID requisition, String title, String questionsJson) {
        UUID id = Ids.newId();
        admin.update("""
                insert into rec.job_opening (tenant_id, id, requisition_id, code, title_vi, status, opened_at,
                       screening_questions)
                values (?, ?, ?, ?, ?, 'OPEN', now(), cast(? as jsonb))""",
                tenant, id, requisition, "OP-" + id.toString().substring(24), title,
                questionsJson == null ? "[]" : questionsJson);
        return id;
    }

    static void hiringTeam(JdbcTemplate admin, UUID opening, UUID userId) {
        admin.update("update rec.job_opening set hiring_team = cast(? as jsonb) where id = ?",
                "[{\"user_account_id\":\"" + userId + "\",\"role\":\"HIRING_MANAGER\"}]", opening);
    }
}

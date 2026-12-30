package vn.yourhrm.people.internal.application.appraisal;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Reads of the appraisal tables (cycles, appraisals, goals, reviews) as views. */
@Component
@HrTransactional(readOnly = true)
public class AppraisalRecords {

    public record CycleView(UUID id, UUID legalEntityId, String code, String name, String cycleType,
            LocalDate periodStart, LocalDate periodEnd, UUID templateId, Map<String, Object> population, String phase,
            LocalDate goalSettingDue, LocalDate midReviewDue, LocalDate selfReviewDue, LocalDate managerReviewDue,
            LocalDate calibrationDue, boolean peerReviewEnabled, Instant launchedAt, Instant finalisedAt,
            int appraisalCount, int version) {
    }

    public record AppraisalView(UUID id, UUID employmentId, UUID personId, UUID legalEntityId, String employeeNo,
            String employeeName, String appraisalType, UUID cycleId, String cycleCode, UUID templateId,
            UUID contractId, LocalDate periodStart, LocalDate periodEnd, String status, String goalsStatus,
            UUID reviewerEmploymentId, BigDecimal selfScore, BigDecimal managerScore, String proposedRatingCode,
            BigDecimal score, String ratingCode, String recommendation, UUID calibrationSessionId,
            String calibrationReason, Instant finalisedAt, Instant acknowledgedAt, String employeeComment,
            UUID probationDecisionId, int version, String goalsReopenReason, BigDecimal peerAverage,
            int peersSubmitted, int peersInvited) {

        /** The employee's view: peer reviews are anonymous to the employee (PPL-P2C-06). */
        public AppraisalView withoutPeers() {
            return new AppraisalView(id, employmentId, personId, legalEntityId, employeeNo, employeeName, appraisalType,
                    cycleId, cycleCode, templateId, contractId, periodStart, periodEnd, status, goalsStatus,
                    reviewerEmploymentId, selfScore, managerScore, proposedRatingCode, score, ratingCode, recommendation,
                    calibrationSessionId, calibrationReason, finalisedAt, acknowledgedAt, employeeComment,
                    probationDecisionId, version, goalsReopenReason, null, 0, 0);
        }

        public boolean closed() {
            return "FINALISED".equals(status) || "CANCELLED".equals(status);
        }

        public boolean probation() {
            return "PROBATION".equals(appraisalType);
        }
    }

    public record GoalView(UUID id, UUID cycleId, UUID appraisalId, String goalLevel, UUID orgUnitId,
            UUID parentGoalId, UUID kpiId, String goalKind, String title, String description, String unit,
            BigDecimal targetValue, BigDecimal actualValue, BigDecimal weight, BigDecimal progressPct, int sortOrder,
            int version, String status, Instant supersededAt, String supersededReason) {

        /** Not replaced after a reopen (PPL-P2C-08): scored, weighted, editable. */
        public boolean active() {
            return !"SUPERSEDED".equals(status);
        }
    }

    public record CheckinView(UUID id, UUID goalId, LocalDate checkinDate, BigDecimal actualValue,
            BigDecimal progressPct, String comment, Instant createdAt) {
    }

    public record ReviewView(UUID id, UUID appraisalId, String reviewerType, UUID reviewerEmploymentId,
            String reviewerName, Map<String, BigDecimal> goalScores, Map<String, BigDecimal> competencyScores,
            BigDecimal overallScore, String recommendation, String comment, String status, Instant submittedAt,
            int version) {
    }

    static final String APPRAISAL_SELECT = """
            select a.*, e.person_id, e.legal_entity_id, e.employee_no, p.full_name, peer.peer_average,
                   peer.peers_submitted, peer.peers_invited
              from hr.appraisal a
              join hr.employment e on e.tenant_id = a.tenant_id and e.id = a.employment_id
              join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
              left join lateral (
                    select round(avg(r.overall_score) filter (where r.status = 'SUBMITTED'), 2) as peer_average,
                           count(*) filter (where r.status = 'SUBMITTED') as peers_submitted,
                           count(*) as peers_invited
                      from hr.appraisal_review r
                     where r.tenant_id = a.tenant_id and r.appraisal_id = a.id and r.reviewer_type = 'PEER') peer on true
            """;

    private final HrDb db;
    private final HrJson json;

    public AppraisalRecords(HrDb db, HrJson json) {
        this.db = db;
        this.json = json;
    }

    public CycleView cycle(UUID id) {
        return db.jdbc().sql("""
                        select c.*, (select count(*) from hr.appraisal a where a.tenant_id = c.tenant_id
                                       and a.cycle_id = c.id and a.status <> 'CANCELLED') as n
                          from hr.appraisal_cycle c where c.tenant_id = :t and c.id = :id""")
                .param("t", tenant()).param("id", id).query((rs, n) -> cycle(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Appraisal cycle", id));
    }

    public List<CycleView> cycles(String phase, Integer year) {
        return db.jdbc().sql("""
                        select c.*, (select count(*) from hr.appraisal a where a.tenant_id = c.tenant_id
                                       and a.cycle_id = c.id and a.status <> 'CANCELLED') as n
                          from hr.appraisal_cycle c where c.tenant_id = :t
                           and (cast(:ph as text) is null or c.phase = :ph)
                           and (cast(:y as int) is null or extract(year from c.period_end) = :y)
                         order by c.period_start desc, c.code""")
                .param("t", tenant()).param("ph", phase).param("y", year).query((rs, n) -> cycle(rs)).list();
    }

    public AppraisalView appraisal(UUID id) {
        return db.jdbc().sql(APPRAISAL_SELECT + " where a.tenant_id = :t and a.id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> appraisal(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Appraisal", id));
    }

    public List<AppraisalView> appraisalsOfCycle(UUID cycleId) {
        return db.jdbc().sql(APPRAISAL_SELECT + " where a.tenant_id = :t and a.cycle_id = :c order by e.employee_no")
                .param("t", tenant()).param("c", cycleId).query((rs, n) -> appraisal(rs)).list();
    }

    public List<GoalView> goalsOfAppraisal(UUID appraisalId) {
        return db.jdbc().sql("""
                        select * from hr.kpi_goal where tenant_id = :t and appraisal_id = :a
                         order by sort_order, created_at, id""")
                .param("t", tenant()).param("a", appraisalId).query((rs, n) -> goal(rs)).list();
    }

    /** The ACTIVE individual goals of an appraisal: the ones scored and weighted (PPL-P2C-08). */
    public List<GoalView> activeGoalsOfAppraisal(UUID appraisalId) {
        return goalsOfAppraisal(appraisalId).stream().filter(GoalView::active).toList();
    }

    /** Company and org-unit goals of a cycle. */
    public List<GoalView> cycleGoals(UUID cycleId) {
        return db.jdbc().sql("""
                        select * from hr.kpi_goal where tenant_id = :t and cycle_id = :c and appraisal_id is null
                         order by goal_level, sort_order, created_at, id""")
                .param("t", tenant()).param("c", cycleId).query((rs, n) -> goal(rs)).list();
    }

    public GoalView goal(UUID id) {
        return db.jdbc().sql("select * from hr.kpi_goal where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> goal(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Goal", id));
    }

    public List<CheckinView> checkins(UUID appraisalId) {
        return db.jdbc().sql("""
                        select c.* from hr.kpi_goal_checkin c
                          join hr.kpi_goal g on g.tenant_id = c.tenant_id and g.id = c.goal_id
                         where c.tenant_id = :t and g.appraisal_id = :a order by c.checkin_date, c.created_at""")
                .param("t", tenant()).param("a", appraisalId)
                .query((rs, n) -> new CheckinView(rs.getObject("id", UUID.class), rs.getObject("goal_id", UUID.class),
                        rs.getObject("checkin_date", LocalDate.class), rs.getBigDecimal("actual_value"),
                        rs.getBigDecimal("progress_pct"), rs.getString("comment"), instant(rs, "created_at")))
                .list();
    }

    public List<ReviewView> reviews(UUID appraisalId) {
        return db.jdbc().sql("""
                        select r.*, p.full_name from hr.appraisal_review r
                          left join hr.employment e on e.tenant_id = r.tenant_id and e.id = r.reviewer_employment_id
                          left join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where r.tenant_id = :t and r.appraisal_id = :a order by r.reviewer_type, r.created_at""")
                .param("t", tenant()).param("a", appraisalId).query((rs, n) -> review(rs)).list();
    }

    // ------------------------------------------------------------------------------------------------ mapping

    private CycleView cycle(ResultSet rs) throws SQLException {
        return new CycleView(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("code"), rs.getString("name"), rs.getString("cycle_type"),
                rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class),
                rs.getObject("template_id", UUID.class), json.map(rs.getString("population")), rs.getString("phase"),
                rs.getObject("goal_setting_due", LocalDate.class), rs.getObject("mid_review_due", LocalDate.class),
                rs.getObject("self_review_due", LocalDate.class), rs.getObject("manager_review_due", LocalDate.class),
                rs.getObject("calibration_due", LocalDate.class), rs.getBoolean("peer_review_enabled"),
                instant(rs, "launched_at"), instant(rs, "finalised_at"), rs.getInt("n"), rs.getInt("version"));
    }

    static AppraisalView appraisal(ResultSet rs) throws SQLException {
        return new AppraisalView(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("employee_no"), rs.getString("full_name"), rs.getString("appraisal_type"),
                rs.getObject("cycle_id", UUID.class), rs.getString("cycle_code"), rs.getObject("template_id", UUID.class),
                rs.getObject("contract_id", UUID.class), rs.getObject("period_start", LocalDate.class),
                rs.getObject("period_end", LocalDate.class), rs.getString("status"), rs.getString("goals_status"),
                rs.getObject("reviewer_employment_id", UUID.class), rs.getBigDecimal("self_score"),
                rs.getBigDecimal("manager_score"), rs.getString("proposed_rating_code"), rs.getBigDecimal("score"),
                rs.getString("rating_code"), rs.getString("recommendation"),
                rs.getObject("calibration_session_id", UUID.class), rs.getString("calibration_reason"),
                instant(rs, "finalised_at"), instant(rs, "acknowledged_at"), rs.getString("employee_comment"),
                rs.getObject("probation_decision_id", UUID.class), rs.getInt("version"),
                rs.getString("goals_reopen_reason"), rs.getBigDecimal("peer_average"), rs.getInt("peers_submitted"),
                rs.getInt("peers_invited"));
    }

    static GoalView goal(ResultSet rs) throws SQLException {
        return new GoalView(rs.getObject("id", UUID.class), rs.getObject("cycle_id", UUID.class),
                rs.getObject("appraisal_id", UUID.class), rs.getString("goal_level"),
                rs.getObject("org_unit_id", UUID.class), rs.getObject("parent_goal_id", UUID.class),
                rs.getObject("kpi_id", UUID.class), rs.getString("goal_kind"), rs.getString("title"),
                rs.getString("description"), rs.getString("unit"), rs.getBigDecimal("target_value"),
                rs.getBigDecimal("actual_value"), rs.getBigDecimal("weight"), rs.getBigDecimal("progress_pct"),
                rs.getInt("sort_order"), rs.getInt("version"), rs.getString("status"), instant(rs, "superseded_at"),
                rs.getString("superseded_reason"));
    }

    private ReviewView review(ResultSet rs) throws SQLException {
        return new ReviewView(rs.getObject("id", UUID.class), rs.getObject("appraisal_id", UUID.class),
                rs.getString("reviewer_type"), rs.getObject("reviewer_employment_id", UUID.class),
                rs.getString("full_name"), scores(rs.getString("goal_scores")),
                scores(rs.getString("competency_scores")), rs.getBigDecimal("overall_score"),
                rs.getString("recommendation"), rs.getString("comment"), rs.getString("status"),
                instant(rs, "submitted_at"), rs.getInt("version"));
    }

    private Map<String, BigDecimal> scores(String text) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        json.map(text).forEach((k, v) -> out.put(k, AppraisalConfigService.dec(v)));
        return out;
    }

    static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}

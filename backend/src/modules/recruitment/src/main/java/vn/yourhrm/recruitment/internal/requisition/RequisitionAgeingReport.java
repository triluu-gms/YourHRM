package vn.yourhrm.recruitment.internal.requisition;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.OrgStructureLabels;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * R-02 requisition status and ageing (BRD 05 §reports): requisitions in the caller's {@code rec.planning_report.view}
 * scope with their status, days open and approval cycle time, plus counts by status and ageing bucket. Days open run
 * from creation to closing (or today); the approval cycle runs from the last submission to approval. No salary data.
 */
@Service
public class RequisitionAgeingReport {

    static final List<String> OPEN = List.of("DRAFT", "PENDING_APPROVAL", "RETURNED", "APPROVED", "ON_HOLD");
    static final List<String> BUCKETS = List.of("0-30", "31-60", "61-90", "90+");

    public record Row(UUID id, String code, UUID legalEntityId, UUID orgUnitId, String orgUnitName, UUID positionId,
            String classification, String status, int vacancies, int filledCount, int reservedCount,
            int openVacancies, Instant createdAt, Instant submittedAt, Instant approvedAt, Instant closedAt,
            int daysOpen, BigDecimal approvalCycleDays, String ageingBucket) {
    }

    public record Report(List<Row> rows, Map<String, Integer> byStatus, Map<String, Integer> byAgeing,
            BigDecimal averageApprovalCycleDays, int openVacancies) {
    }

    private final RecDb db;
    private final AuthorizationService authz;
    private final OrgStructureLabels labels;

    public RequisitionAgeingReport(RecDb db, AuthorizationService authz, OrgStructureLabels labels) {
        this.db = db;
        this.authz = authz;
        this.labels = labels;
    }

    /**
     * @param includeClosed false (default): open statuses only (draft to on hold)
     */
    @RecTransactional(readOnly = true)
    public Report report(UUID legalEntityId, UUID orgUnitId, String status, boolean includeClosed) {
        ScopePredicate scope = authz.scopeFor(RecruitmentPermissions.PLANNING_REPORT_VIEW, RequisitionService.today());
        SqlFragment f = scope.toSql(new ScopePredicate.Columns("legal_entity_id", "org_unit_id", "work_location_id",
                null), "sc");
        var spec = db.jdbc().sql("""
                        select id, code, legal_entity_id, org_unit_id, position_id, classification, status, vacancies,
                               filled_count, reserved_count, created_at, submitted_at, approved_at, closed_at,
                               (coalesce(closed_at, now())::date - created_at::date) as days_open,
                               case when approved_at is not null and submitted_at is not null
                                    then round(extract(epoch from (approved_at - submitted_at)) / 86400.0, 1)
                               end as approval_days
                          from rec.requisition
                         where tenant_id = :t and """ + f.sql() + "\n" + """
                           and (cast(:le as uuid) is null or legal_entity_id = :le)
                           and (cast(:ou as uuid) is null or org_unit_id = :ou)
                           and (cast(:st as text) is null or status = :st)
                           and (:all or status in (:open))
                         order by created_at
                         limit 5000""")
                .param("t", TenantContext.current().tenantId()).param("le", legalEntityId).param("ou", orgUnitId)
                .param("st", status == null || status.isBlank() ? null : status.strip())
                .param("all", includeClosed || (status != null && !status.isBlank())).param("open", OPEN);
        for (var e : f.params().entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        List<Raw> raws = spec.query((rs, n) -> new Raw(rs.getObject("id", UUID.class), rs.getString("code"),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("org_unit_id", UUID.class),
                rs.getObject("position_id", UUID.class), rs.getString("classification"), rs.getString("status"),
                rs.getInt("vacancies"), rs.getInt("filled_count"), rs.getInt("reserved_count"),
                ts(rs.getTimestamp("created_at")), ts(rs.getTimestamp("submitted_at")),
                ts(rs.getTimestamp("approved_at")), ts(rs.getTimestamp("closed_at")), rs.getInt("days_open"),
                rs.getBigDecimal("approval_days"))).list();

        Map<UUID, OrgStructureLabels.Label> units = labels.orgUnits(raws.stream().map(Raw::orgUnitId)
                .filter(Objects::nonNull).collect(Collectors.toSet()), RequisitionService.today());
        List<Row> rows = new ArrayList<>();
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        Map<String, Integer> byAgeing = new LinkedHashMap<>();
        BUCKETS.forEach(b -> byAgeing.put(b, 0));
        BigDecimal cycleSum = BigDecimal.ZERO;
        int cycles = 0;
        int open = 0;
        for (Raw r : raws) {
            boolean active = OPEN.contains(r.status());
            int openVac = active ? Math.max(0, r.vacancies() - r.filled() - r.reserved()) : 0;
            String bucket = r.daysOpen() <= 30 ? "0-30" : r.daysOpen() <= 60 ? "31-60" : r.daysOpen() <= 90 ? "61-90"
                    : "90+";
            OrgStructureLabels.Label unit = r.orgUnitId() == null ? null : units.get(r.orgUnitId());
            rows.add(new Row(r.id(), r.code(), r.legalEntityId(), r.orgUnitId(), unit == null ? null : unit.name(),
                    r.positionId(), r.classification(), r.status(), r.vacancies(), r.filled(), r.reserved(), openVac,
                    r.createdAt(), r.submittedAt(), r.approvedAt(), r.closedAt(), r.daysOpen(), r.approvalDays(),
                    bucket));
            byStatus.merge(r.status(), 1, Integer::sum);
            byAgeing.merge(bucket, 1, Integer::sum);
            if (r.approvalDays() != null) {
                cycleSum = cycleSum.add(r.approvalDays());
                cycles++;
            }
            open += openVac;
        }
        return new Report(rows, byStatus, byAgeing,
                cycles == 0 ? null : cycleSum.divide(BigDecimal.valueOf(cycles), 1, RoundingMode.HALF_UP), open);
    }

    private record Raw(UUID id, String code, UUID legalEntityId, UUID orgUnitId, UUID positionId,
            String classification, String status, int vacancies, int filled, int reserved, Instant createdAt,
            Instant submittedAt, Instant approvedAt, Instant closedAt, int daysOpen, BigDecimal approvalDays) {
    }

    private static Instant ts(java.sql.Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}

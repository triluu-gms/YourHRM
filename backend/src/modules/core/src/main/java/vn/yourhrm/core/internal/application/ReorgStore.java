package vn.yourhrm.core.internal.application;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of the reorg package tables ({@code core.reorg_package / reorg_change / reorg_mapping}, Dev1 core-p2). */
@Component
class ReorgStore {

    private final JdbcClient jdbc;
    private final CoreJson json;

    ReorgStore(JdbcClient jdbc, CoreJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    record Pkg(UUID id, String code, String name, String description, LocalDate effectiveDate, UUID legalEntityId,
            boolean retro, String retroReason, String status, UUID workflowInstanceId, Map<String, Object> impact,
            LocalDate payrollLockedThrough, Instant submittedAt, UUID submittedBy, Instant decidedAt,
            Instant scheduledAt, Instant activatedAt, Instant mappingCompletedAt, Integer movedCount,
            Integer failedCount, String errorMessage, String cancelReason, Instant createdAt, UUID createdBy,
            int version) {
    }

    record Change(UUID id, int seqNo, String changeType, UUID orgUnitId, UUID targetOrgUnitId, UUID newParentId,
            Map<String, Object> attributes, String status, String errorMessage) {
    }

    record Mapping(UUID id, UUID changeId, String mappingType, UUID positionId, UUID employmentId, UUID assignmentKey,
            String employeeNo, String employeeName, UUID fromOrgUnitId, UUID toOrgUnitId, UUID toPositionId,
            String status, String errorMessage) {
    }

    private UUID tenant() {
        return TenantContext.current().tenantId();
    }

    Optional<Pkg> find(UUID id) {
        return jdbc.sql("select * from core.reorg_package where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> pkg(rs)).optional();
    }

    /** Locks the package row for the rest of the transaction. */
    Pkg lock(UUID id) {
        return jdbc.sql("select * from core.reorg_package where tenant_id = :t and id = :id for no key update")
                .param("t", tenant()).param("id", id).query((rs, n) -> pkg(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Reorg package", id));
    }

    List<Pkg> list(String status) {
        return jdbc.sql("""
                        select * from core.reorg_package where tenant_id = :t
                           and (cast(:s as text) is null or status = :s)
                         order by effective_date desc, code""")
                .param("t", tenant()).param("s", status).query((rs, n) -> pkg(rs)).list();
    }

    List<UUID> due(LocalDate day) {
        return jdbc.sql("""
                        select id from core.reorg_package where tenant_id = :t and status = 'SCHEDULED'
                           and effective_date <= :d order by effective_date, code""")
                .param("t", tenant()).param("d", day).query(UUID.class).list();
    }

    List<Change> changes(UUID packageId) {
        return jdbc.sql("select * from core.reorg_change where tenant_id = :t and reorg_package_id = :p order by seq_no")
                .param("t", tenant()).param("p", packageId)
                .query((rs, n) -> new Change(rs.getObject("id", UUID.class), rs.getInt("seq_no"),
                        rs.getString("change_type"), rs.getObject("org_unit_id", UUID.class),
                        rs.getObject("target_org_unit_id", UUID.class), rs.getObject("new_parent_id", UUID.class),
                        json.map(rs.getString("new_attributes")), rs.getString("status"),
                        rs.getString("error_message")))
                .list();
    }

    List<Mapping> mappings(UUID packageId) {
        return jdbc.sql("""
                        select * from core.reorg_mapping where tenant_id = :t and reorg_package_id = :p
                         order by mapping_type, from_org_unit_id, employee_no, created_at""")
                .param("t", tenant()).param("p", packageId)
                .query((rs, n) -> new Mapping(rs.getObject("id", UUID.class),
                        rs.getObject("reorg_change_id", UUID.class), rs.getString("mapping_type"),
                        rs.getObject("position_id", UUID.class), rs.getObject("employment_id", UUID.class),
                        rs.getObject("assignment_key", UUID.class), rs.getString("employee_no"),
                        rs.getString("employee_name"), rs.getObject("from_org_unit_id", UUID.class),
                        rs.getObject("to_org_unit_id", UUID.class), rs.getObject("to_position_id", UUID.class),
                        rs.getString("status"), rs.getString("error_message")))
                .list();
    }

    void setStatus(UUID id, String status) {
        jdbc.sql("""
                        update core.reorg_package set status = :s, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("u", TenantContext.current().userAccountId()).param("t", tenant())
                .param("id", id).update();
    }

    void bump(UUID id) {
        jdbc.sql("update core.reorg_package set updated_by = :u, version = version + 1 where tenant_id = :t and id = :id")
                .param("u", TenantContext.current().userAccountId()).param("t", tenant()).param("id", id).update();
    }

    private Pkg pkg(ResultSet rs) throws SQLException {
        String impact = rs.getString("impact_summary");
        return new Pkg(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getString("description"), rs.getObject("effective_date", LocalDate.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getBoolean("is_retro"), rs.getString("retro_reason"),
                rs.getString("status"), rs.getObject("workflow_instance_id", UUID.class),
                impact == null ? null : json.map(impact), rs.getObject("payroll_locked_through", LocalDate.class),
                instant(rs, "submitted_at"), rs.getObject("submitted_by", UUID.class), instant(rs, "decided_at"),
                instant(rs, "scheduled_at"), instant(rs, "activated_at"), instant(rs, "mapping_completed_at"),
                (Integer) rs.getObject("moved_count"), (Integer) rs.getObject("failed_count"),
                rs.getString("error_message"), rs.getString("cancel_reason"), instant(rs, "created_at"),
                rs.getObject("created_by", UUID.class), rs.getInt("version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        java.sql.Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}

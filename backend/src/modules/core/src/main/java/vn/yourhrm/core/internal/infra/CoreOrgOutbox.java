package vn.yourhrm.core.internal.infra;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.yourhrm.core.api.OrgRestructured;
import vn.yourhrm.core.api.PositionChanged;
import vn.yourhrm.core.api.ReorgPackageStatusChanged;
import vn.yourhrm.core.api.ReorgRetroActivated;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;

/**
 * Transactional outbox of the organisation / position events of Dev1 core-p2 (ADR-0028): {@link OrgRestructured} as
 * {@code core.ReorgActivated}, {@link ReorgPackageStatusChanged} and {@link PositionChanged}, written to
 * {@code core.outbox_event} in the transaction of the change so People, T&amp;A, Payroll and Recruitment can react
 * from the bus. Ids, codes, dates and counts only (D7).
 */
@Component
class CoreOrgOutbox {

    private static final Logger log = LoggerFactory.getLogger(CoreOrgOutbox.class);

    private final JdbcClient jdbc;
    private final CoreJson json;

    CoreOrgOutbox(JdbcClient jdbc, CoreJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @EventListener
    void on(OrgRestructured e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", e.tenantId());
        p.put("packageId", e.packageId());
        p.put("packageCode", e.packageCode());
        p.put("effectiveFrom", e.effectiveDate().toString());
        p.put("affectedOrgUnitIds", e.affectedOrgUnitIds());
        p.put("createdOrgUnitIds", e.createdOrgUnitIds());
        p.put("closedOrgUnitIds", e.closedOrgUnitIds());
        p.put("movedOrgUnitIds", e.movedOrgUnitIds());
        p.put("managerChangedOrgUnitIds", e.managerChangedOrgUnitIds());
        p.put("legalEntityIds", e.legalEntityIds());
        p.put("unitMappings", e.unitMappings().stream().map(m -> Map.of("fromOrgUnitId", m.fromOrgUnitId(),
                "toOrgUnitId", m.toOrgUnitId(), "changeType", m.changeType())).toList());
        p.put("employeeMappingCount", e.employeeMappingCount());
        p.put("positionMappingCount", e.positionMappingCount());
        p.put("retro", e.retro());
        p.put("payrollLockedThrough", e.payrollLockedThrough() == null ? null : e.payrollLockedThrough().toString());
        UUID le = e.legalEntityIds().size() == 1 ? e.legalEntityIds().iterator().next() : null;
        write(e.tenantId(), le, "core.reorg_package", e.packageId(), OrgRestructured.TYPE, e, p);
    }

    /** CORE-P2-04: the attendance / payroll periods a retro package changed, for Payroll and T&amp;A. */
    @EventListener
    void on(ReorgRetroActivated e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", e.tenantId());
        p.put("packageId", e.packageId());
        p.put("packageCode", e.packageCode());
        p.put("effectiveFrom", e.affectedFrom().toString());
        p.put("affectedFrom", e.affectedFrom().toString());
        p.put("affectedThrough", e.affectedThrough().toString());
        p.put("legalEntityIds", e.legalEntityIds());
        p.put("affectedOrgUnitIds", e.affectedOrgUnitIds());
        UUID le = e.legalEntityIds().size() == 1 ? e.legalEntityIds().iterator().next() : null;
        write(e.tenantId(), le, "core.reorg_package", e.packageId(), ReorgRetroActivated.TYPE, e, p);
    }

    @EventListener
    void on(ReorgPackageStatusChanged e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", e.tenantId());
        p.put("packageId", e.packageId());
        p.put("packageCode", e.packageCode());
        p.put("previousStatus", e.previousStatus());
        p.put("status", e.status());
        p.put("effectiveFrom", e.effectiveDate().toString());
        p.put("moved", e.moved());
        p.put("failed", e.failed());
        write(e.tenantId(), null, "core.reorg_package", e.packageId(), ReorgPackageStatusChanged.TYPE, e, p);
    }

    @EventListener
    void on(PositionChanged e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tenantId", e.tenantId());
        p.put("positionId", e.positionId());
        p.put("code", e.code());
        p.put("change", e.change());
        p.put("effectiveFrom", e.effectiveFrom().toString());
        p.put("legalEntityId", e.legalEntityId());
        p.put("orgUnitId", e.orgUnitId());
        p.put("jobTitleId", e.jobTitleId());
        p.put("status", e.status());
        p.put("fteBudget", e.fteBudget() == null ? null : e.fteBudget().toPlainString());
        p.put("reorgPackageId", e.reorgPackageId());
        write(e.tenantId(), e.legalEntityId(), "core.position", e.positionId(), PositionChanged.TYPE, e, p);
    }

    private void write(UUID tenant, UUID legalEntity, String aggregateType, UUID aggregateId, String type,
            Object event, Map<String, Object> payload) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            log.warn("{} for tenant {} published outside a read-write transaction; not outboxed",
                    event.getClass().getSimpleName(), tenant);
            return;
        }
        jdbc.sql("""
                        insert into core.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id,
                               event_type, effective_date, correlation_id, payload)
                        values (:t, :id, :le, :at, :aid, :type, cast(:eff as date), :corr, cast(:payload as jsonb))""")
                .param("t", tenant).param("id", Ids.newId()).param("le", legalEntity).param("at", aggregateType)
                .param("aid", aggregateId).param("type", type).param("eff", payload.get("effectiveFrom"))
                .param("corr", RequestOrigin.optional().map(RequestOrigin::correlationId).orElse(null))
                .param("payload", json.write(payload))
                .update();
    }

    static List<String> types() {
        return List.of(OrgRestructured.TYPE, ReorgRetroActivated.TYPE, ReorgPackageStatusChanged.TYPE,
                PositionChanged.TYPE);
    }
}

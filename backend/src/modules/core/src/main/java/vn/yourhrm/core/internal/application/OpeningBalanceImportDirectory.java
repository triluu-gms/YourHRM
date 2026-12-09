package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.ImportType.ControlCheck;
import vn.yourhrm.core.api.ImportType.Definition;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceImports;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Core's side of the go-live onboarding SPI (US-SAAS-059/061/065): the import catalogue, the import jobs of a legal
 * entity with their reconciliation and mapping state, and the legal entity facts SaaS's cut-over plan needs. Reads
 * only {@code core.*} in the current tenant; no staged row and no P3 value leaves Core.
 */
@Component
class OpeningBalanceImportDirectory implements OpeningBalanceImports {

    private final JdbcClient jdbc;
    private final ImportTypeRegistry registry;

    OpeningBalanceImportDirectory(JdbcClient jdbc, ImportTypeRegistry registry) {
        this.jdbc = jdbc;
        this.registry = registry;
    }

    @Override
    public List<ImportTypeInfo> types() {
        return registry.all().stream().map(t -> {
            Definition d = t.definition();
            return new ImportTypeInfo(d.code(), d.ownerModule(), d.nameVi(), d.nameEn(), d.templateVersion(),
                    d.openingBalance(), d.dependsOn(), d.controlChecks().stream().map(ControlCheck::code).toList());
        }).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<JobInfo> jobs(UUID legalEntityId) {
        return jdbc.sql("""
                select j.id, j.import_type, j.mode, j.status, j.legal_entity_id, j.as_of_date, j.row_count,
                       j.error_count, j.warning_count,
                       (select count(*) from jsonb_array_elements(coalesce(j.column_mapping, '[]'::jsonb)) m
                         where m -> 'target' is null or jsonb_typeof(m -> 'target') = 'null')::int,
                       (select count(*) from core.import_reconciliation r
                         where r.tenant_id = j.tenant_id and r.import_job_id = j.id and r.status = 'MISMATCH')::int,
                       (select count(*) from core.import_reconciliation r
                         where r.tenant_id = j.tenant_id and r.import_job_id = j.id and r.status = 'WAIVED')::int,
                       j.created_at, j.signed_off_at, j.committed_at
                  from core.import_job j
                 where j.tenant_id = :t and (j.legal_entity_id is null or j.legal_entity_id = :le)
                 order by j.created_at desc, j.id desc limit 1000""")
                .param("t", tenant()).param("le", legalEntityId)
                .query((rs, n) -> new JobInfo(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, LocalDate.class), rs.getInt(7),
                        rs.getInt(8), rs.getInt(9), rs.getInt(10), rs.getInt(11), rs.getInt(12),
                        instant(rs.getObject(13, OffsetDateTime.class)), instant(rs.getObject(14, OffsetDateTime.class)),
                        instant(rs.getObject(15, OffsetDateTime.class))))
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ReconciliationLine> reconciliation(List<UUID> jobIds) {
        if (jobIds == null || jobIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                select r.import_job_id, j.import_type, r.check_code, r.grain_key, r.control_value, r.staged_value,
                       r.committed_value, r.tolerance, r.status, r.waiver_reason
                  from core.import_reconciliation r
                  join core.import_job j on j.tenant_id = r.tenant_id and j.id = r.import_job_id
                 where r.tenant_id = :t and r.import_job_id = any(cast(:ids as uuid[]))
                 order by j.import_type, r.check_code, r.grain_key""")
                .param("t", tenant()).param("ids", jobIds.toArray(UUID[]::new))
                .query((rs, n) -> new ReconciliationLine(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getBigDecimal(5), rs.getBigDecimal(6),
                        rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getString(9), rs.getString(10)))
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> legalEntityCode(UUID legalEntityId) {
        return jdbc.sql("select code from core.legal_entity where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", legalEntityId).query(String.class).optional();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasOrgUnits(UUID legalEntityId) {
        return jdbc.sql("""
                select exists (select 1 from core.org_unit_version
                                where tenant_id = :t and legal_entity_id = :le)""")
                .param("t", tenant()).param("le", legalEntityId).query(Boolean.class).single();
    }

    private static Instant instant(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}

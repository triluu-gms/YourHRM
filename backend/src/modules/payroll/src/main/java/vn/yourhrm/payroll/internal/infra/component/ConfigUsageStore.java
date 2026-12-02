package vn.yourhrm.payroll.internal.infra.component;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.component.ApprovedRunGuard;
import vn.yourhrm.payroll.internal.domain.component.ConfigSnapshot;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.RunUsage;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Reads around the configuration snapshot (BR-PAY-004/072, US-PAY-011): the PUBLISHED formula versions a snapshot
 * embeds, and which protected payroll runs used a component version.
 *
 * <p>"Used by" is read from {@code pay.run_config_snapshot.payload} (the run's frozen configuration, written in the
 * {@link ConfigSnapshot#FORMAT} shape): a run uses a version when its snapshot lists the version id under
 * {@code components[*].versions[*].id}; matched with jsonb containment. The run's pay period comes from
 * {@code pay.pay_period} ({@code period_end} inclusive).
 */
@Component
public class ConfigUsageStore {

    /** A version id with one protected run that used it. */
    public record VersionUsage(UUID versionId, RunUsage usage) {
    }

    private final PayDb db;

    public ConfigUsageStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /**
     * The protected runs ({@link ApprovedRunGuard#PROTECTED_RUN_STATUSES} or ever approved; never CANCELLED) whose
     * config snapshot contains a version of the component, restricted to one version when {@code versionId} is set.
     * Ordered by version, then pay period and run number.
     */
    public List<VersionUsage> usages(UUID componentId, UUID versionId) {
        return db.jdbc().sql("""
                        select v.id as version_id, r.id as run_id, r.run_no, r.status, p.period_start, p.period_end
                          from pay.component_version v
                          join pay.run_config_snapshot s
                            on s.tenant_id = v.tenant_id
                           and s.payload @> jsonb_build_object('components', jsonb_build_array(
                                 jsonb_build_object('versions', jsonb_build_array(
                                   jsonb_build_object('id', v.id::text)))))
                          join pay.payroll_run r on r.tenant_id = s.tenant_id and r.config_snapshot_id = s.id
                          join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
                         where v.tenant_id = :t and v.component_id = :c
                           and (cast(:vid as uuid) is null or v.id = cast(:vid as uuid))
                           and r.status <> 'CANCELLED'
                           and (r.status in (:protected) or r.approved_at is not null)
                         order by v.id, p.period_start, r.run_no""")
                .param("t", tenant()).param("c", componentId).param("vid", versionId)
                .param("protected", ApprovedRunGuard.PROTECTED_RUN_STATUSES)
                .query((rs, n) -> new VersionUsage(rs.getObject("version_id", UUID.class),
                        new RunUsage(rs.getObject("run_id", UUID.class), rs.getString("run_no"),
                                rs.getString("status"), EffectivePeriod.ofInclusive(
                                        rs.getObject("period_start", LocalDate.class),
                                        rs.getObject("period_end", LocalDate.class)))))
                .list();
    }

    /**
     * The protected runs whose config snapshot embeds a version of lookup table {@code tableId} (restricted to one
     * version when {@code versionId} is set): {@code lookupTables[*].versions[*].id}, format {@code /2}.
     */
    public List<VersionUsage> lookupUsages(UUID tableId, UUID versionId) {
        return db.jdbc().sql("""
                        select v.id as version_id, r.id as run_id, r.run_no, r.status, p.period_start, p.period_end
                          from pay.lookup_table_version v
                          join pay.run_config_snapshot s
                            on s.tenant_id = v.tenant_id
                           and s.payload @> jsonb_build_object('lookupTables', jsonb_build_array(
                                 jsonb_build_object('versions', jsonb_build_array(
                                   jsonb_build_object('id', v.id::text)))))
                          join pay.payroll_run r on r.tenant_id = s.tenant_id and r.config_snapshot_id = s.id
                          join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
                         where v.tenant_id = :t and v.lookup_table_id = :tb
                           and (cast(:vid as uuid) is null or v.id = cast(:vid as uuid))
                           and r.status <> 'CANCELLED'
                           and (r.status in (:protected) or r.approved_at is not null)
                         order by v.id, p.period_start, r.run_no""")
                .param("t", tenant()).param("tb", tableId).param("vid", versionId)
                .param("protected", ApprovedRunGuard.PROTECTED_RUN_STATUSES)
                .query((rs, n) -> new VersionUsage(rs.getObject("version_id", UUID.class),
                        new RunUsage(rs.getObject("run_id", UUID.class), rs.getString("run_no"),
                                rs.getString("status"), EffectivePeriod.ofInclusive(
                                        rs.getObject("period_start", LocalDate.class),
                                        rs.getObject("period_end", LocalDate.class)))))
                .list();
    }

    /**
     * The protected runs whose config snapshot embeds a version of formula {@code formulaId} (one version when
     * {@code versionId} is set): {@code formulas[*].versions[*].id}.
     */
    public List<VersionUsage> formulaUsages(UUID formulaId, UUID versionId) {
        return db.jdbc().sql("""
                        select v.id as version_id, r.id as run_id, r.run_no, r.status, p.period_start, p.period_end
                          from pay.formula_version v
                          join pay.run_config_snapshot s
                            on s.tenant_id = v.tenant_id
                           and s.payload @> jsonb_build_object('formulas', jsonb_build_array(
                                 jsonb_build_object('versions', jsonb_build_array(
                                   jsonb_build_object('id', v.id::text)))))
                          join pay.payroll_run r on r.tenant_id = s.tenant_id and r.config_snapshot_id = s.id
                          join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
                         where v.tenant_id = :t and v.formula_id = :f
                           and (cast(:vid as uuid) is null or v.id = cast(:vid as uuid))
                           and r.status <> 'CANCELLED'
                           and (r.status in (:protected) or r.approved_at is not null)
                         order by v.id, p.period_start, r.run_no""")
                .param("t", tenant()).param("f", formulaId).param("vid", versionId)
                .param("protected", ApprovedRunGuard.PROTECTED_RUN_STATUSES)
                .query((rs, n) -> new VersionUsage(rs.getObject("version_id", UUID.class),
                        new RunUsage(rs.getObject("run_id", UUID.class), rs.getString("run_no"),
                                rs.getString("status"), EffectivePeriod.ofInclusive(
                                        rs.getObject("period_start", LocalDate.class),
                                        rs.getObject("period_end", LocalDate.class)))))
                .list();
    }

    /**
     * The codes of the lookup tables the given formula versions reference ({@code TABLE:} and {@code BANDS:} entries
     * of {@code pay.formula_version.dependencies}, US-PAY-005).
     */
    public List<String> referencedLookupCodes(Collection<UUID> formulaVersionIds) {
        if (formulaVersionIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select distinct substr(d, strpos(d, ':') + 1) as code
                          from pay.formula_version fv, unnest(fv.dependencies) as d
                         where fv.tenant_id = :t and fv.id in (:ids)
                           and (d like 'TABLE:%' or d like 'BANDS:%')
                         order by 1""")
                .param("t", tenant()).param("ids", formulaVersionIds).query(String.class).list();
    }

    /** The PUBLISHED versions of the given formulas that overlap {@code period}. */
    public List<ConfigSnapshot.FormulaVersion> publishedFormulaVersions(Collection<UUID> formulaIds,
            EffectivePeriod period) {
        if (formulaIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select fv.id, fv.formula_id, f.code, fv.version_no, fv.valid_from, fv.valid_to, fv.expression,
                               fv.expression_sha256, fv.language_version
                          from pay.formula_version fv
                          join pay.formula f on f.tenant_id = fv.tenant_id and f.id = fv.formula_id
                         where fv.tenant_id = :t and fv.formula_id in (:ids) and fv.status = 'PUBLISHED'
                           and fv.valid_during && daterange(cast(:from as date), cast(:to as date), '[)')""")
                .param("t", tenant()).param("ids", formulaIds).param("from", period.validFrom())
                .param("to", period.validTo())
                .query((rs, n) -> new ConfigSnapshot.FormulaVersion(rs.getObject("id", UUID.class),
                        rs.getObject("formula_id", UUID.class), rs.getString("code"), rs.getInt("version_no"),
                        new EffectivePeriod(rs.getObject("valid_from", LocalDate.class),
                                rs.getObject("valid_to", LocalDate.class)),
                        rs.getString("expression"), rs.getString("expression_sha256"),
                        rs.getString("language_version")))
                .list();
    }
}

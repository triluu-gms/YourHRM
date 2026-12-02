package vn.yourhrm.payroll.internal.infra.legal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.run_config_snapshot} (append-only, deduplicated by {@code config_sha256}, review M6) and of the
 * legal parameter keys the tenant's configuration refers to (BR-PAY-010, US-PAY-024).
 */
@Component
public class RunConfigSnapshotStore {

    /** A stored snapshot row (payload not loaded). */
    public record SnapshotRow(UUID id, String configSha256, UUID legalPackId, long legalPackVersion,
            int overrideVersion, String configVersion, int payloadBytes) {
    }

    private final PayDb db;

    public RunConfigSnapshotStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /**
     * The LPS keys referenced in {@code period}: {@code PARAM:<key>} dependencies of the PUBLISHED formula versions and
     * the {@code pit_cap_param_key} of the ACTIVE component versions overlapping it. Sorted, distinct.
     */
    public List<String> referencedParamKeys(EffectivePeriod period) {
        return db.jdbc().sql("""
                        select key from (
                          select substr(d, 7) as key
                            from pay.formula_version fv, unnest(fv.dependencies) d
                           where fv.tenant_id = :t and fv.status = 'PUBLISHED' and d like 'PARAM:%'
                             and fv.valid_during && daterange(cast(:from as date), cast(:to as date), '[)')
                          union
                          select cv.pit_cap_param_key
                            from pay.component_version cv
                           where cv.tenant_id = :t and cv.status = 'ACTIVE' and cv.pit_cap_param_key is not null
                             and cv.valid_during && daterange(cast(:from as date), cast(:to as date), '[)')
                        ) k
                        order by key""")
                .param("t", tenant()).param("from", period.validFrom()).param("to", period.validTo())
                .query(String.class).list();
    }

    /**
     * Inserts the snapshot unless the tenant already has one with this hash ({@code ON CONFLICT DO NOTHING}).
     *
     * @return the id of the row with that hash and whether this call created it
     */
    public Inserted insert(String sha256, UUID packId, long packVersion, int overrideVersion, String configVersion,
            String payloadJson) {
        UUID id = Ids.newId();
        int bytes = payloadJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        int n = db.jdbc().sql("""
                        insert into pay.run_config_snapshot (tenant_id, id, config_sha256, legal_pack_id,
                               legal_pack_version, override_version, config_version, payload, payload_bytes,
                               created_by)
                        values (:t, :id, :sha, :pack, :pv, :ov, :cv, cast(:payload as jsonb), :bytes, :by)
                        on conflict (tenant_id, config_sha256) do nothing""")
                .param("t", tenant()).param("id", id).param("sha", sha256).param("pack", packId)
                .param("pv", packVersion).param("ov", overrideVersion).param("cv", configVersion)
                .param("payload", payloadJson).param("bytes", bytes)
                .param("by", TenantContext.current().userAccountId()).update();
        SnapshotRow row = bySha(sha256).orElseThrow();
        return new Inserted(row, n == 1);
    }

    public record Inserted(SnapshotRow row, boolean created) {
    }

    public Optional<SnapshotRow> bySha(String sha256) {
        return db.jdbc().sql("""
                        select id, config_sha256, legal_pack_id, legal_pack_version, override_version, config_version,
                               coalesce(payload_bytes, 0) as payload_bytes
                          from pay.run_config_snapshot where tenant_id = :t and config_sha256 = :sha""")
                .param("t", tenant()).param("sha", sha256)
                .query((rs, i) -> new SnapshotRow(rs.getObject("id", UUID.class), rs.getString("config_sha256"),
                        rs.getObject("legal_pack_id", UUID.class), rs.getLong("legal_pack_version"),
                        rs.getInt("override_version"), rs.getString("config_version"), rs.getInt("payload_bytes")))
                .optional();
    }
}

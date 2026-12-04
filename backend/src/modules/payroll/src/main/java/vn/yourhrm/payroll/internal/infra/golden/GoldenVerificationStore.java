package vn.yourhrm.payroll.internal.infra.golden;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** {@code pay.golden_pack_verification} (US-PAY-120, P17-02). */
@Component
public class GoldenVerificationStore {

    private static final TypeReference<Map<String, Integer>> COUNTS = new TypeReference<>() {
    };
    private static final TypeReference<List<Map<String, Object>>> FINDINGS = new TypeReference<>() {
    };

    /** A stored verification; {@code global} when the row belongs to the platform (global tenant). */
    public record Row(UUID id, UUID tenantId, long legalPackVersion, String goldenPackVersion, String kernelVersion,
            boolean blocking, boolean deterministic, Map<String, Integer> counts, List<Map<String, Object>> findings,
            String report, String reportSha256, String status, UUID verifiedBy, Instant verifiedAt,
            String decision, String consultant, String note, UUID signedBy, Instant signedAt, int version) {
    }

    private static final String COLUMNS = """
            id, tenant_id, legal_pack_version, golden_pack_version, kernel_version, blocking, deterministic,
            counts::text as counts, findings::text as findings, report, report_sha256, status, verified_by,
            verified_at, signoff_decision, signoff_consultant, signoff_note, signed_by, signed_at, version""";

    private final PayDb db;
    private final JsonMapper json;

    public GoldenVerificationStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    /** Supersedes the current verification of the version (caller's tenant) and inserts the new one as CURRENT. */
    public UUID insert(long legalPackVersion, String goldenPackVersion, String kernelVersion, boolean blocking,
            boolean deterministic, String countsJson, String findingsJson, String report, String sha256) {
        db.jdbc().sql("""
                        update pay.golden_pack_verification set status = 'SUPERSEDED', updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and legal_pack_version = :v and status = 'CURRENT'""")
                .param("by", actor()).param("t", tenant()).param("v", legalPackVersion).update();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.golden_pack_verification (tenant_id, id, legal_pack_version,
                               golden_pack_version, kernel_version, blocking, deterministic, counts, findings, report,
                               report_sha256, verified_by, created_by, updated_by)
                        values (:t, :id, :v, :g, :k, :blocking, :det, cast(:counts as jsonb),
                                cast(:findings as jsonb), :report, :sha, :by, :by, :by)""")
                .param("t", tenant()).param("id", id).param("v", legalPackVersion).param("g", goldenPackVersion)
                .param("k", kernelVersion).param("blocking", blocking).param("det", deterministic)
                .param("counts", countsJson).param("findings", findingsJson).param("report", report)
                .param("sha", sha256).param("by", actor()).update();
        return id;
    }

    /**
     * The CURRENT verification of the version: the caller's tenant's own one first, else the global one (RLS lets a
     * tenant read global rows).
     */
    public Optional<Row> current(long legalPackVersion) {
        return db.jdbc().sql("select " + COLUMNS + """
                         from pay.golden_pack_verification
                        where legal_pack_version = :v and status = 'CURRENT'
                          and tenant_id in (:t, sys.global_tenant_id())
                        order by (tenant_id = :t) desc
                        limit 1""")
                .param("v", legalPackVersion).param("t", tenant()).query(this::map).optional();
    }

    /** Records the sign-off on an unsigned CURRENT row of the caller's tenant; false when it changed meanwhile. */
    public boolean signOff(UUID id, int version, String decision, String consultant, String note) {
        return db.jdbc().sql("""
                        update pay.golden_pack_verification
                           set signoff_decision = :d, signoff_consultant = :c, signoff_note = :n, signed_by = :by,
                               signed_at = now(), updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :ver and status = 'CURRENT'
                           and signoff_decision is null""")
                .param("d", decision).param("c", consultant).param("n", note).param("by", actor())
                .param("t", tenant()).param("id", id).param("ver", version).update() == 1;
    }

    private Row map(ResultSet rs, int i) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
                rs.getLong("legal_pack_version"), rs.getString("golden_pack_version"), rs.getString("kernel_version"),
                rs.getBoolean("blocking"), rs.getBoolean("deterministic"), json.readValue(rs.getString("counts"),
                        COUNTS), json.readValue(rs.getString("findings"), FINDINGS), rs.getString("report"),
                rs.getString("report_sha256"), rs.getString("status"), rs.getObject("verified_by", UUID.class),
                instant(rs, "verified_at"), rs.getString("signoff_decision"), rs.getString("signoff_consultant"),
                rs.getString("signoff_note"), rs.getObject("signed_by", UUID.class), instant(rs, "signed_at"),
                rs.getInt("version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}

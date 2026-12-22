package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** The tenant's audit chain verification reports (US-CORE-092): scheduled and manual runs, newest first. */
@Service
public class AuditVerificationQueries {

    public record VerificationView(UUID id, String trigger, String mode, Instant startedAt, Instant finishedAt,
            long fromSeq, long toSeq, long lastSealedSeq, long unsealedCount, List<Map<String, Object>> breaks,
            int anchorsChecked, List<Map<String, Object>> anchorMismatches, int wormChecked,
            List<Map<String, Object>> wormMismatches, boolean intact, UUID requestedBy) {
    }

    private final JdbcClient jdbc;
    private final CoreJson json;

    public AuditVerificationQueries(JdbcClient jdbc, CoreJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private static final String SELECT = """
            select id, trigger_type, mode, started_at, finished_at, from_seq, to_seq, last_sealed_seq, unsealed_count,
                   breaks::text, anchors_checked, anchor_mismatches::text, worm_checked, worm_mismatches::text, intact,
                   requested_by
              from audit.chain_verification""";

    @Transactional(readOnly = true)
    public List<VerificationView> list(Boolean intact, int limit) {
        if (limit < 1 || limit > 200) {
            throw ApiException.unprocessable("invalid-limit", "1 <= limit <= 200");
        }
        return jdbc.sql(SELECT + " where tenant_id = :t and (cast(:intact as boolean) is null or intact = :intact)"
                        + " order by started_at desc limit :n")
                .param("t", TenantContext.current().tenantId()).param("intact", intact).param("n", limit)
                .query(this::map).list();
    }

    @Transactional(readOnly = true)
    public VerificationView get(UUID id) {
        return jdbc.sql(SELECT + " where tenant_id = :t and id = :id")
                .param("t", TenantContext.current().tenantId()).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Chain verification", id));
    }

    private VerificationView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new VerificationView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getObject(4, OffsetDateTime.class).toInstant(),
                rs.getObject(5) == null ? null : rs.getObject(5, OffsetDateTime.class).toInstant(), rs.getLong(6),
                rs.getLong(7), rs.getLong(8), rs.getLong(9), json.listOfMaps(rs.getString(10)), rs.getInt(11),
                json.listOfMaps(rs.getString(12)), rs.getInt(13), json.listOfMaps(rs.getString(14)), rs.getBoolean(15),
                rs.getObject(16, UUID.class));
    }
}

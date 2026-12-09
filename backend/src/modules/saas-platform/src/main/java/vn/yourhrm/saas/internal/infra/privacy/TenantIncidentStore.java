package vn.yourhrm.saas.internal.infra.privacy;

import static vn.yourhrm.saas.internal.infra.privacy.ConsentStore.ts;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/** The security incidents a tenant was named in ({@code saas.security_incident_tenant}, own rows under RLS). */
@Repository
public class TenantIncidentStore {

    public record TenantIncident(UUID incidentId, @JsonRawValue String summary, Instant noticeDueAt,
            Instant notifiedAt, String noticeChannel, String noticeText) {
    }

    private final SaasDb db;

    public TenantIncidentStore(SaasDb db) {
        this.db = db;
    }

    public List<TenantIncident> list(UUID tenant) {
        return db.jdbc().sql("""
                        select incident_id, summary::text, notice_due_at, notified_at, notice_channel, notice_text
                          from saas.security_incident_tenant where tenant_id = :t order by created_at desc""")
                .param("t", tenant)
                .query((rs, n) -> new TenantIncident(rs.getObject(1, UUID.class), rs.getString(2),
                        ts(rs, "notice_due_at"), ts(rs, "notified_at"), rs.getString(5), rs.getString(6)))
                .list();
    }
}

package vn.yourhrm.saas.internal.infra.support;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * Support tickets ({@code saas.support_ticket}, {@code saas.support_ticket_event}): the tenant side on {@link SaasDb}
 * (RLS), the vendor's support desk on {@link PlatformDb} (all tenants).
 */
@Repository
public class SupportTicketStore {

    public record Ticket(UUID tenantId, UUID id, String ticketNo, String severity, String moduleCode, String subject,
            String description, String locale, @JsonRawValue String context, String status, UUID createdBy,
            Instant createdAt, Instant firstResponseDueAt, Instant resolutionDueAt, Instant firstResponseAt,
            Instant resolvedAt, Instant closedAt, UUID assignedOperatorId, Instant updatedAt) {
    }

    public record Event(UUID id, String actorType, UUID actorId, String kind, String statusTo, String body,
            Instant createdAt) {
    }

    private static final String COLUMNS = """
            tenant_id, id, ticket_no, severity, module_code, subject, description, locale, context::text, status,
            created_by, created_at, first_response_due_at, resolution_due_at, first_response_at, resolved_at,
            closed_at, assigned_operator_id, updated_at""";

    private final SaasDb saas;
    private final PlatformDb platform;

    public SupportTicketStore(SaasDb saas, PlatformDb platform) {
        this.saas = saas;
        this.platform = platform;
    }

    private JdbcClient jdbc(boolean operator) {
        return operator ? platform.jdbc() : saas.jdbc();
    }

    public String nextTicketNo() {
        return saas.jdbc().sql("""
                        select 'SUP-' || to_char(now() at time zone 'Asia/Ho_Chi_Minh', 'YYYY') || '-'
                               || lpad(nextval('saas.support_ticket_no_seq')::text, 6, '0')""")
                .query(String.class).single();
    }

    public void insert(UUID tenantId, UUID id, String ticketNo, String severity, String module, String subject,
            String description, String locale, String contextJson, UUID createdBy, Instant createdAt,
            Instant firstDue, Instant resolutionDue) {
        saas.jdbc().sql("""
                        insert into saas.support_ticket (tenant_id, id, ticket_no, severity, module_code, subject,
                               description, locale, context, created_by, created_at, first_response_due_at, resolution_due_at)
                        values (:t, :id, :no, :sev, :m, :s, :d, :l, cast(:c as jsonb), :u, :ca, :fd, :rd)""")
                .param("t", tenantId).param("id", id).param("no", ticketNo).param("sev", severity)
                .param("m", module).param("s", subject).param("d", description).param("l", locale)
                .param("c", contextJson).param("u", createdBy).param("ca", Timestamp.from(createdAt)).param("fd", Timestamp.from(firstDue))
                .param("rd", Timestamp.from(resolutionDue)).update();
    }

    public List<Ticket> list(boolean operator, boolean openOnly, UUID tenantId, int limit) {
        return jdbc(operator).sql("select " + COLUMNS + """
                         from saas.support_ticket
                        where (not :open or status not in ('RESOLVED', 'CLOSED'))
                          and (cast(:t as uuid) is null or tenant_id = :t)
                        order by case when status in ('RESOLVED', 'CLOSED') then 1 else 0 end, resolution_due_at,
                                 created_at desc
                        limit :n""")
                .param("open", openOnly).param("t", tenantId).param("n", limit)
                .query(SupportTicketStore::ticket).list();
    }

    public Optional<Ticket> find(boolean operator, UUID tenantId, UUID id, boolean forUpdate) {
        return jdbc(operator).sql("select " + COLUMNS + " from saas.support_ticket where tenant_id = :t and id = :id"
                        + (forUpdate ? " for update" : ""))
                .param("t", tenantId).param("id", id).query(SupportTicketStore::ticket).optional();
    }

    public Optional<Ticket> findByNo(String ticketNo) {
        return saas.jdbc().sql("select " + COLUMNS + " from saas.support_ticket where ticket_no = :no")
                .param("no", ticketNo).query(SupportTicketStore::ticket).optional();
    }

    public List<Event> events(boolean operator, UUID tenantId, UUID ticketId) {
        return jdbc(operator).sql("""
                        select id, actor_type, actor_id, kind, status_to, body, created_at from saas.support_ticket_event
                         where tenant_id = :t and ticket_id = :id order by created_at, id""")
                .param("t", tenantId).param("id", ticketId)
                .query((rs, n) -> new Event(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant()))
                .list();
    }

    public void addEvent(boolean operator, UUID tenantId, UUID ticketId, String actorType, UUID actorId, String kind,
            String statusTo, String body) {
        jdbc(operator).sql("""
                        insert into saas.support_ticket_event (tenant_id, ticket_id, actor_type, actor_id, kind,
                               status_to, body)
                        values (:t, :tk, :at, :a, :k, :s, :b)""")
                .param("t", tenantId).param("tk", ticketId).param("at", actorType).param("a", actorId)
                .param("k", kind).param("s", statusTo).param("b", body).update();
    }

    /** New status; first operator response, resolution and closing times are stamped once. */
    public void update(boolean operator, UUID tenantId, UUID id, String status, boolean operatorResponded,
            UUID assignee) {
        jdbc(operator).sql("""
                        update saas.support_ticket
                           set status = :s,
                               first_response_at = case when :resp then coalesce(first_response_at, now())
                                                        else first_response_at end,
                               resolved_at = case when :s = 'RESOLVED' then coalesce(resolved_at, now())
                                                  when :s in ('OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER') then null
                                                  else resolved_at end,
                               closed_at = case when :s = 'CLOSED' then now() else closed_at end,
                               assigned_operator_id = coalesce(cast(:a as uuid), assigned_operator_id),
                               updated_at = now()
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("resp", operatorResponded).param("a", assignee).param("t", tenantId)
                .param("id", id).update();
    }

    private static Ticket ticket(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Ticket(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getString(10), rs.getObject(11, UUID.class), ts(rs, 12), ts(rs, 13), ts(rs, 14), ts(rs, 15),
                ts(rs, 16), ts(rs, 17), rs.getObject(18, UUID.class), ts(rs, 19));
    }

    private static Instant ts(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toInstant();
    }
}

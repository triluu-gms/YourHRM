package vn.yourhrm.core.internal.infra;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Core's consumer dedupe store on {@code core.inbox_message} (ADR-0028 consumer template, like People's
 * {@code HrInbox}): advisory lock on (consumer, event id), skip an event already PROCESSED / SKIPPED, otherwise run the
 * handler in the caller's Core transaction. Core's transaction manager is JPA, which takes no savepoints, so a failing
 * handler is not parked as FAILED here: the exception propagates, the whole transaction (inbox row included) rolls
 * back, and the bus retries the delivery and keeps the error on its job (DEAD after the last attempt). Must be called
 * inside a Core transaction with the tenant bound.
 */
@Component
public class CoreInbox {

    /**
     * PROCESSED (applied), SKIPPED (nothing to do), DUPLICATE (already handled); FAILED is kept for callers written
     * against the People template and is never returned (a failure propagates).
     */
    public enum Outcome { PROCESSED, SKIPPED, DUPLICATE, FAILED }

    private final JdbcClient jdbc;

    public CoreInbox(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Handles {@code eventId} once for {@code consumer}; {@code handler} returns true when it applied something. */
    public Outcome handle(String consumer, UUID eventId, String eventType, Supplier<Boolean> handler) {
        UUID tenant = TenantContext.current().tenantId();
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", consumer + eventId)
                .query((rs, n) -> 1).single();
        List<String> previous = jdbc.sql("""
                        select status from core.inbox_message where consumer = :c and event_id = :e and tenant_id = :t
                         order by received_at desc limit 1""")
                .param("c", consumer).param("e", eventId).param("t", tenant).query(String.class).list();
        if (!previous.isEmpty() && !"FAILED".equals(previous.getFirst()) && !"RECEIVED".equals(previous.getFirst())) {
            return Outcome.DUPLICATE;
        }
        if (previous.isEmpty()) {
            jdbc.sql("""
                            insert into core.inbox_message (consumer, event_id, tenant_id, event_type, status, attempts)
                            values (:c, :e, :t, :type, 'RECEIVED', 0)""")
                    .param("c", consumer).param("e", eventId).param("t", tenant).param("type", eventType).update();
        }
        Outcome outcome = Boolean.TRUE.equals(handler.get()) ? Outcome.PROCESSED : Outcome.SKIPPED;
        jdbc.sql("""
                        update core.inbox_message set status = :s, attempts = attempts + 1, last_error = null,
                               processed_at = now()
                         where consumer = :c and event_id = :e and tenant_id = :t""")
                .param("s", outcome.name()).param("c", consumer).param("e", eventId).param("t", tenant).update();
        return outcome;
    }
}

package vn.yourhrm.recruitment.internal.hire;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Consumer dedupe and dead-letter store on {@code rec.inbox_message} (ADR-0028 consumer template, same as T&amp;A's):
 * advisory lock on (consumer, event id), skip an event already PROCESSED / SKIPPED, run the handler in its own
 * Recruitment transaction (a savepoint, so a failure keeps the FAILED row). Handlers never put PII in error messages.
 *
 * <p>The module's inbox: the only Recruitment consumers of other modules' asynchronous events are the hand-off
 * ones (People); Core workflow callbacks run synchronously in the deciding transaction and need none.
 */
@Component
public class HireInbox {

    private static final Logger log = LoggerFactory.getLogger(HireInbox.class);
    private static final int MAX_ERROR = 500;

    public enum Outcome { PROCESSED, SKIPPED, DUPLICATE, FAILED }

    private final RecDb db;
    private final TransactionTemplate tx;
    private final TransactionTemplate nested;
    private final JsonMapper json;

    public HireInbox(RecDb db, @Qualifier(RecDb.TX) PlatformTransactionManager recTm, JsonMapper json) {
        this.db = db;
        this.json = json;
        this.tx = new TransactionTemplate(recTm);
        this.nested = new TransactionTemplate(recTm);
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    /** Name-based id of an in-process event without envelope id (type + JSON with sorted keys). */
    public UUID contentId(String eventType, Object event) {
        String content = json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsString(event);
        return UUID.nameUUIDFromBytes((eventType + "|" + content).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Runs {@code handler} once per (consumer, event) in a Recruitment transaction of the bound tenant. The handler
     * returns true when it applied something (PROCESSED), false when nothing applied (SKIPPED).
     */
    public Outcome receive(String consumer, UUID eventId, String eventType, Supplier<Boolean> handler) {
        return tx.execute(s -> handle(consumer, eventId, eventType, handler));
    }

    private Outcome handle(String consumer, UUID eventId, String eventType, Supplier<Boolean> handler) {
        UUID tenant = TenantContext.current().tenantId();
        db.jdbc().sql("select pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", consumer + eventId)
                .query((rs, n) -> 1).single();
        List<String> previous = db.jdbc().sql("""
                        select status from rec.inbox_message where consumer = :c and event_id = :e and tenant_id = :t
                         order by received_at desc limit 1""")
                .param("c", consumer).param("e", eventId).param("t", tenant).query(String.class).list();
        if (!previous.isEmpty() && !"FAILED".equals(previous.getFirst()) && !"RECEIVED".equals(previous.getFirst())) {
            return Outcome.DUPLICATE;
        }
        if (previous.isEmpty()) {
            db.jdbc().sql("""
                            insert into rec.inbox_message (consumer, event_id, tenant_id, event_type, status, attempts)
                            values (:c, :e, :t, :type, 'RECEIVED', 0)""")
                    .param("c", consumer).param("e", eventId).param("t", tenant).param("type", eventType).update();
        }
        Outcome outcome;
        String error = null;
        try {
            Boolean applied = nested.execute(s -> handler.get());
            outcome = Boolean.TRUE.equals(applied) ? Outcome.PROCESSED : Outcome.SKIPPED;
        } catch (RuntimeException ex) {
            outcome = Outcome.FAILED;
            String m = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            error = m.length() > MAX_ERROR ? m.substring(0, MAX_ERROR) : m;
            log.warn("Inbox {} event {} ({}) failed: {}", consumer, eventId, eventType, ex.getClass().getSimpleName());
        }
        db.jdbc().sql("""
                        update rec.inbox_message set status = :s, attempts = attempts + 1, last_error = :err,
                               processed_at = case when :s = 'FAILED' then null else now() end
                         where consumer = :c and event_id = :e and tenant_id = :t""")
                .param("s", outcome.name()).param("err", error).param("c", consumer).param("e", eventId)
                .param("t", tenant).update();
        return outcome;
    }
}

package vn.yourhrm.saas.internal.infra;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SaaS's consumer dedupe on {@code saas.inbox_message} (ADR-0028 consumer template), like Payroll's: advisory lock on
 * (consumer, event id), skip an event already PROCESSED / SKIPPED, otherwise run the handler in a savepoint of the
 * caller's SaaS transaction. A failure is recorded as FAILED and rethrown, so the bus retries the delivery.
 */
@Component
public class SaasInbox {

    public enum Outcome { PROCESSED, SKIPPED, DUPLICATE }

    private static final int MAX_ERROR = 500;

    private final SaasDb db;
    private final TransactionTemplate nested;

    public SaasInbox(SaasDb db, @Qualifier(SaasDb.TX) PlatformTransactionManager tm) {
        this.db = db;
        this.nested = new TransactionTemplate(tm);
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    /** {@code handler} returns true when it applied something (PROCESSED), false for nothing to do (SKIPPED). */
    public Outcome handle(String consumer, UUID eventId, String eventType, Supplier<Boolean> handler) {
        UUID tenant = TenantContext.current().tenantId();
        db.jdbc().sql("select pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", consumer + eventId)
                .query((rs, n) -> 1).single();
        List<String> previous = db.jdbc().sql("""
                        select status from saas.inbox_message where consumer = :c and event_id = :e and tenant_id = :t
                         order by received_at desc limit 1""")
                .param("c", consumer).param("e", eventId).param("t", tenant).query(String.class).list();
        if (!previous.isEmpty() && ("PROCESSED".equals(previous.getFirst()) || "SKIPPED".equals(previous.getFirst()))) {
            return Outcome.DUPLICATE;
        }
        if (previous.isEmpty()) {
            db.jdbc().sql("""
                            insert into saas.inbox_message (consumer, event_id, tenant_id, event_type, status, attempts)
                            values (:c, :e, :t, :type, 'RECEIVED', 0)""")
                    .param("c", consumer).param("e", eventId).param("t", tenant).param("type", eventType).update();
        }
        try {
            boolean applied = Boolean.TRUE.equals(nested.execute(s -> handler.get()));
            Outcome outcome = applied ? Outcome.PROCESSED : Outcome.SKIPPED;
            mark(consumer, eventId, tenant, outcome.name(), null);
            return outcome;
        } catch (RuntimeException ex) {
            String m = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            mark(consumer, eventId, tenant, "FAILED", m.length() > MAX_ERROR ? m.substring(0, MAX_ERROR) : m);
            throw ex;
        }
    }

    private void mark(String consumer, UUID eventId, UUID tenant, String status, String error) {
        db.jdbc().sql("""
                        update saas.inbox_message set status = :s, attempts = attempts + 1, last_error = :err,
                               processed_at = case when :s = 'FAILED' then null else now() end
                         where consumer = :c and event_id = :e and tenant_id = :t""")
                .param("s", status).param("err", error).param("c", consumer).param("e", eventId).param("t", tenant)
                .update();
    }
}

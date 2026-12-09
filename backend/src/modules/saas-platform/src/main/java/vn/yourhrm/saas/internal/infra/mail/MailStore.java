package vn.yourhrm.saas.internal.infra.mail;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * System e-mail ({@code saas.mail_sender}, {@code saas.mail_message}) and its {@code mail.Send} jobs on queue
 * {@code mail}. Tenant-side statements need the tenant bound (RLS).
 */
@Repository
public class MailStore {

    public static final String QUEUE = "mail";
    public static final String JOB_TYPE = "mail.Send";

    public record Sender(String displayName, String replyTo, Instant updatedAt, UUID updatedBy) {
    }

    public record Message(UUID id, UUID deliveryId, String toAddress, String subject, String body, String bodyFormat,
            String attachment, String status) {
    }

    public record Job(UUID tenantId, UUID id, int attempts, String payload) {
    }

    private final SaasDb saas;
    private final PlatformDb platform;

    public MailStore(SaasDb saas, PlatformDb platform) {
        this.saas = saas;
        this.platform = platform;
    }

    public Optional<Sender> sender() {
        return saas.jdbc().sql("select display_name, reply_to, updated_at, updated_by from saas.mail_sender")
                .query((rs, n) -> new Sender(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant(),
                        rs.getObject(4, UUID.class)))
                .optional();
    }

    public void saveSender(UUID tenantId, String displayName, String replyTo, UUID userId) {
        saas.jdbc().sql("""
                        insert into saas.mail_sender (tenant_id, display_name, reply_to, updated_by)
                        values (:t, :n, :r, :u)
                        on conflict (tenant_id) do update set display_name = excluded.display_name,
                               reply_to = excluded.reply_to, updated_at = now(), updated_by = excluded.updated_by""")
                .param("t", tenantId).param("n", displayName).param("r", replyTo).param("u", userId).update();
    }

    /** A QUEUED message and its job (pointer payload, idempotent on the message id). Returns the job id. */
    public UUID enqueue(UUID tenantId, UUID mailId, UUID deliveryId, String to, String toMasked, String subject,
            String body, String format, String attachmentJson) {
        saas.jdbc().sql("""
                        insert into saas.mail_message (tenant_id, id, delivery_id, to_address, to_masked, subject, body,
                               body_format, attachment)
                        values (:t, :id, :d, :to, :masked, :s, :b, :f, cast(:a as jsonb))""")
                .param("t", tenantId).param("id", mailId).param("d", deliveryId).param("to", to)
                .param("masked", toMasked).param("s", subject).param("b", body).param("f", format)
                .param("a", attachmentJson).update();
        UUID job = saas.jdbc().sql("""
                        insert into saas.job (tenant_id, queue, job_type, priority, payload, idempotency_key)
                        values (:t, :q, :type, 4, jsonb_build_object('mail_id', cast(:id as text)), cast(:id as text))
                        returning id""")
                .param("t", tenantId).param("q", QUEUE).param("type", JOB_TYPE).param("id", mailId)
                .query(UUID.class).single();
        saas.jdbc().sql("update saas.mail_message set job_id = :j where tenant_id = :t and id = :id")
                .param("j", job).param("t", tenantId).param("id", mailId).update();
        return job;
    }

    public List<Job> claim(String worker, int limit, int tenantCap) {
        return saas.jdbc().sql("""
                        select tenant_id, id, attempts, payload::text from saas.claim_jobs(:q, :w, :n, :cap)""")
                .param("q", QUEUE).param("w", worker).param("n", limit).param("cap", tenantCap)
                .query((rs, n) -> new Job(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getString(4)))
                .list();
    }

    public Optional<Message> message(UUID id) {
        return saas.jdbc().sql("""
                        select id, delivery_id, to_address, subject, body, body_format, attachment::text, status
                          from saas.mail_message where id = :id""")
                .param("id", id)
                .query((rs, n) -> new Message(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getString(8)))
                .optional();
    }

    /** Messages of the bound tenant sent in the last minute (rate limit). */
    public int sentLastMinute() {
        return saas.jdbc().sql("""
                        select count(*) from saas.mail_message
                         where sent_at > now() - interval '1 minute' and sent_at is not null""")
                .query(Integer.class).single();
    }

    /**
     * SENT or FAILED (final). Once SENT the address, subject and body are cleared (data minimisation); a FAILED
     * message keeps them so the tenant can retry it from the job monitor.
     */
    public void finish(UUID tenantId, UUID id, String status, String providerMessageId, String error) {
        saas.jdbc().sql("""
                        update saas.mail_message
                           set status = :s, provider_message_id = coalesce(:p, provider_message_id), last_error = :e,
                               attempts = attempts + 1, sent_at = case when :s = 'SENT' then now() else sent_at end,
                               finished_at = now(),
                               to_address = case when :s = 'SENT' then null else to_address end,
                               subject = case when :s = 'SENT' then null else subject end,
                               body = case when :s = 'SENT' then null else body end
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("p", providerMessageId).param("e", error).param("t", tenantId)
                .param("id", id).update();
    }

    public void attemptFailed(UUID tenantId, UUID id, String error) {
        saas.jdbc().sql("""
                        update saas.mail_message set attempts = attempts + 1, last_error = :e
                         where tenant_id = :t and id = :id""")
                .param("e", error).param("t", tenantId).param("id", id).update();
    }

    public void succeedJob(UUID tenantId, UUID jobId) {
        saas.jdbc().sql("""
                        update saas.job set state = 'SUCCEEDED', finished_at = now(), last_error = null
                         where tenant_id = :t and id = :id""")
                .param("t", tenantId).param("id", jobId).update();
    }

    /** READY again at {@code retryAt}; {@code refund} gives back the claim's attempt (rate-limited, not failed). */
    public void retryJob(UUID tenantId, UUID jobId, Instant retryAt, String error, boolean refund) {
        saas.jdbc().sql("""
                        update saas.job set state = 'READY', not_before = :at, last_error = :e,
                               attempts = case when :refund then greatest(attempts - 1, 0) else attempts end
                         where tenant_id = :t and id = :id""")
                .param("at", java.sql.Timestamp.from(retryAt)).param("e", error).param("refund", refund)
                .param("t", tenantId).param("id", jobId).update();
    }

    public void deadJob(UUID tenantId, UUID jobId, String error) {
        saas.jdbc().sql("""
                        update saas.job set state = 'DEAD', finished_at = now(), last_error = :e
                         where tenant_id = :t and id = :id""")
                .param("e", error).param("t", tenantId).param("id", jobId).update();
    }

    /** Retried from the tenant job monitor: a FAILED message is QUEUED again. */
    public void requeueByJob(UUID tenantId, UUID jobId) {
        saas.jdbc().sql("""
                        update saas.mail_message set status = 'QUEUED', finished_at = null
                         where tenant_id = :t and job_id = :j and status = 'FAILED' and body is not null""")
                .param("t", tenantId).param("j", jobId).update();
    }

    /** Cancelled from the tenant job monitor: the message stays unsent. */
    public Optional<UUID> cancelByJob(UUID tenantId, UUID jobId) {
        return saas.jdbc().sql("""
                        update saas.mail_message set status = 'CANCELLED', finished_at = now(), to_address = null,
                               subject = null, body = null
                         where tenant_id = :t and job_id = :j and status in ('QUEUED', 'FAILED')
                        returning delivery_id""")
                .param("t", tenantId).param("j", jobId).query(UUID.class).optional();
    }

    // ---------------------------------------------------------------- bounces (operator, platform pool)

    public record Bounce(UUID tenantId, UUID id, UUID deliveryId) {
    }

    public Optional<Bounce> markBounced(String providerMessageId, String reason) {
        return platform.jdbc().sql("""
                        update saas.mail_message set status = 'BOUNCED', last_error = :r, finished_at = now()
                         where provider_message_id = :p and status in ('SENT', 'BOUNCED')
                        returning tenant_id, id, delivery_id""")
                .param("r", reason).param("p", providerMessageId)
                .query((rs, n) -> new Bounce(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class)))
                .optional();
    }
}

package vn.yourhrm.saas.internal.infra.messaging;

import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.instant;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.strings;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.textArray;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.ts;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * Messaging channels, messages, push devices and opt-outs ({@code saas.messaging_channel}, {@code message},
 * {@code push_device}, {@code message_opt_out}) and the {@code message.Send} jobs of queue {@code message}
 * (BR-SAAS-066). Tenant-side statements: the tenant is bound (RLS).
 */
@Repository
public class MessagingStore {

    public static final String QUEUE = "message";
    public static final String JOB_TYPE = "message.Send";

    public record Channel(UUID id, String channel, String providerCode, boolean enabled, String senderName,
            boolean senderRegistered, List<String> credentialFields, List<String> eventCodes, LocalTime windowStart,
            LocalTime windowEnd, Instant updatedAt) {
    }

    public record Message(UUID id, String channel, String purpose, UUID deliveryId, UUID recipientUserId,
            UUID employmentId, String eventCode, String category, String locale, String deepLink,
            String recipientMasked, String status, String suppressedReason, String providerCode,
            String providerMessageId, int attempts, String lastError, Instant notBefore, Instant createdAt,
            Instant sentAt, Instant finishedAt) {
    }

    /** A new message: {@code suppressedReason} null = QUEUED with a job. */
    public record NewMessage(UUID tenantId, UUID id, String channel, String purpose, UUID deliveryId,
            UUID recipientUserId, UUID employmentId, String eventCode, String category, String locale,
            String deepLink, byte[] contentEnc, String recipientMasked, String suppressedReason) {
    }

    public record Device(UUID id, String platform, Instant createdAt, Instant lastSeenAt) {
    }

    public record Token(UUID deviceId, byte[] tokenEnc) {
    }

    public record OptOut(String channel, String category) {
    }

    public record Job(UUID tenantId, UUID id, int attempts, String payload) {
    }

    private static final String CHANNEL = """
            id, channel, provider_code, enabled, sender_name, sender_registered, credential_fields, event_codes,
            window_start, window_end, updated_at""";
    private static final String MESSAGE = """
            id, channel, purpose, delivery_id, recipient_user_id, employment_id, event_code, category, locale, deep_link,
            recipient_masked, status, suppressed_reason, provider_code, provider_message_id, attempts, last_error,
            not_before, created_at, sent_at, finished_at""";

    private final SaasDb saas;

    public MessagingStore(SaasDb saas) {
        this.saas = saas;
    }

    // ---------------------------------------------------------------- channels

    public List<Channel> channels() {
        return saas.jdbc().sql("select " + CHANNEL + " from saas.messaging_channel order by channel")
                .query(MessagingStore::channel).list();
    }

    public Optional<Channel> channel(String channel) {
        return saas.jdbc().sql("select " + CHANNEL + " from saas.messaging_channel where channel = :c")
                .param("c", channel).query(MessagingStore::channel).optional();
    }

    public void saveChannel(UUID tenantId, String channel, String provider, boolean enabled, String sender,
            boolean registered, List<String> eventCodes, LocalTime start, LocalTime end, UUID userId) {
        saas.jdbc().sql("""
                        insert into saas.messaging_channel (tenant_id, channel, provider_code, enabled, sender_name,
                               sender_registered, event_codes, window_start, window_end, updated_by)
                        values (:t, :c, :p, :e, :s, :r, cast(:codes as text[]), :ws, :we, :u)
                        on conflict (tenant_id, channel) do update set provider_code = excluded.provider_code,
                               enabled = excluded.enabled, sender_name = excluded.sender_name,
                               sender_registered = excluded.sender_registered, event_codes = excluded.event_codes,
                               window_start = excluded.window_start, window_end = excluded.window_end,
                               credentials_enc = case when saas.messaging_channel.provider_code = excluded.provider_code
                                                      then saas.messaging_channel.credentials_enc end,
                               credential_fields = case when saas.messaging_channel.provider_code
                                                             = excluded.provider_code
                                                        then saas.messaging_channel.credential_fields
                                                        else '{}' end,
                               updated_at = now(), updated_by = excluded.updated_by,
                               version = saas.messaging_channel.version + 1""")
                .param("t", tenantId).param("c", channel).param("p", provider).param("e", enabled)
                .param("s", sender).param("r", registered).param("codes", textArray(eventCodes))
                .param("ws", start).param("we", end).param("u", userId).update();
    }

    public void setCredentials(UUID tenantId, String channel, String defaultProvider, byte[] sealed,
            List<String> fields, UUID userId) {
        saas.jdbc().sql("""
                        insert into saas.messaging_channel (tenant_id, channel, provider_code, credentials_enc,
                               credential_fields, updated_by)
                        values (:t, :c, :p, :enc, cast(:f as text[]), :u)
                        on conflict (tenant_id, channel) do update set credentials_enc = excluded.credentials_enc,
                               credential_fields = excluded.credential_fields, updated_at = now(),
                               updated_by = excluded.updated_by, version = saas.messaging_channel.version + 1""")
                .param("t", tenantId).param("c", channel).param("p", defaultProvider).param("enc", sealed)
                .param("f", textArray(fields)).param("u", userId).update();
    }

    public Optional<byte[]> credentials(String channel) {
        return saas.jdbc().sql("select credentials_enc from saas.messaging_channel where channel = :c")
                .param("c", channel).query((rs, n) -> rs.getBytes(1)).optional();
    }

    public Set<String> enabledChannelsFor(String eventCode) {
        return new LinkedHashSet<>(saas.jdbc().sql("""
                        select channel from saas.messaging_channel where enabled and :e = any(event_codes)
                         order by channel""")
                .param("e", eventCode).query(String.class).list());
    }

    // ---------------------------------------------------------------- messages

    /** Inserts the message and, when it is QUEUED, its job (pointer payload); returns the job id or null. */
    public UUID insert(NewMessage m, Instant notBefore) {
        String status = m.suppressedReason() == null ? "QUEUED" : "SUPPRESSED";
        saas.jdbc().sql("""
                        insert into saas.message (tenant_id, id, channel, purpose, delivery_id, recipient_user_id,
                               employment_id, event_code, category, locale, deep_link, content_enc, recipient_masked,
                               status, suppressed_reason, not_before, finished_at)
                        values (:t, :id, :c, :p, :d, :u, :e, :ev, :cat, :l, :link, :enc, :masked, :s, :reason, :nb,
                                case when :s = 'SUPPRESSED' then now() end)""")
                .param("t", m.tenantId()).param("id", m.id()).param("c", m.channel()).param("p", m.purpose())
                .param("d", m.deliveryId()).param("u", m.recipientUserId()).param("e", m.employmentId())
                .param("ev", m.eventCode()).param("cat", m.category()).param("l", m.locale())
                .param("link", m.deepLink()).param("enc", m.suppressedReason() == null ? m.contentEnc() : null)
                .param("masked", m.recipientMasked()).param("s", status).param("reason", m.suppressedReason())
                .param("nb", ts(notBefore)).update();
        if (m.suppressedReason() != null) {
            return null;
        }
        UUID job = saas.jdbc().sql("""
                        insert into saas.job (tenant_id, queue, job_type, priority, payload, idempotency_key,
                               not_before)
                        values (:t, :q, :type, :prio, jsonb_build_object('message_id', cast(:id as text)),
                                'message:' || cast(:id as text), coalesce(:nb, now()))
                        returning id""")
                .param("t", m.tenantId()).param("q", QUEUE).param("type", JOB_TYPE)
                .param("prio", "OTP".equals(m.purpose()) ? 2 : 5).param("id", m.id()).param("nb", ts(notBefore))
                .query(UUID.class).single();
        saas.jdbc().sql("update saas.message set job_id = :j where id = :id").param("j", job).param("id", m.id())
                .update();
        return job;
    }

    public Optional<Message> message(UUID id) {
        return saas.jdbc().sql("select " + MESSAGE + " from saas.message where id = :id").param("id", id)
                .query(MessagingStore::message).optional();
    }

    public Optional<byte[]> content(UUID id) {
        return saas.jdbc().sql("select content_enc from saas.message where id = :id").param("id", id)
                .query((rs, n) -> rs.getBytes(1)).optional();
    }

    public List<Message> messages(String channel, String status, int limit) {
        return saas.jdbc().sql("select " + MESSAGE + " from saas.message"
                        + " where (cast(:c as text) is null or channel = :c)"
                        + " and (cast(:s as text) is null or status = :s) order by created_at desc, id desc limit :n")
                .param("c", channel).param("s", status).param("n", limit).query(MessagingStore::message).list();
    }

    /** A final state: the content (number, text) is erased. */
    public void finish(UUID id, String status, String reason, String provider, String providerMessageId,
            String recipientMasked, String error) {
        saas.jdbc().sql("""
                        update saas.message set status = :s, suppressed_reason = :r, provider_code = :p,
                               provider_message_id = :pm, recipient_masked = coalesce(:m, recipient_masked),
                               last_error = coalesce(:e, last_error), content_enc = null, attempts = attempts + :inc,
                               sent_at = case when :s = 'SENT' then now() else sent_at end, finished_at = now()
                         where id = :id and status = 'QUEUED'""")
                .param("s", status).param("r", reason).param("p", provider).param("pm", providerMessageId)
                .param("m", recipientMasked).param("e", error).param("inc", "SUPPRESSED".equals(status) ? 0 : 1)
                .param("id", id).update();
    }

    public void attemptFailed(UUID id, String error) {
        saas.jdbc().sql("update saas.message set attempts = attempts + 1, last_error = :e where id = :id")
                .param("e", error).param("id", id).update();
    }

    public void waitForWindow(UUID id, Instant notBefore) {
        saas.jdbc().sql("update saas.message set not_before = :nb where id = :id").param("nb", ts(notBefore))
                .param("id", id).update();
    }

    // ---------------------------------------------------------------- push devices

    /** Registers (or refreshes) a device token for the user; one live row per token. */
    public UUID registerDevice(UUID tenantId, UUID userId, String platform, byte[] tokenEnc, String tokenHash) {
        saas.jdbc().sql("""
                        update saas.push_device set revoked_at = now()
                         where token_hash = :h and revoked_at is null and user_account_id <> :u""")
                .param("h", tokenHash).param("u", userId).update();
        return saas.jdbc().sql("""
                        insert into saas.push_device (tenant_id, user_account_id, platform, token_enc, token_hash)
                        values (:t, :u, :p, :enc, :h)
                        on conflict (tenant_id, token_hash) where revoked_at is null
                        do update set last_seen_at = now(), platform = excluded.platform,
                               token_enc = excluded.token_enc
                        returning id""")
                .param("t", tenantId).param("u", userId).param("p", platform).param("enc", tokenEnc)
                .param("h", tokenHash).query(UUID.class).single();
    }

    public boolean revokeDevice(UUID id, UUID userId) {
        return saas.jdbc().sql("""
                        update saas.push_device set revoked_at = now()
                         where id = :id and user_account_id = :u and revoked_at is null""")
                .param("id", id).param("u", userId).update() > 0;
    }

    public void revokeDevice(UUID id) {
        saas.jdbc().sql("update saas.push_device set revoked_at = now() where id = :id and revoked_at is null")
                .param("id", id).update();
    }

    public List<Device> devices(UUID userId) {
        return saas.jdbc().sql("""
                        select id, platform, created_at, last_seen_at from saas.push_device
                         where user_account_id = :u and revoked_at is null order by created_at""")
                .param("u", userId).query((rs, n) -> new Device(rs.getObject(1, UUID.class), rs.getString(2),
                        instant(rs.getTimestamp(3)), instant(rs.getTimestamp(4))))
                .list();
    }

    public List<Token> tokens(UUID userId) {
        return saas.jdbc().sql("""
                        select id, token_enc from saas.push_device where user_account_id = :u and revoked_at is null""")
                .param("u", userId).query((rs, n) -> new Token(rs.getObject(1, UUID.class), rs.getBytes(2))).list();
    }

    // ---------------------------------------------------------------- opt-out

    public List<OptOut> optOuts(UUID userId) {
        return saas.jdbc().sql("""
                        select channel, category from saas.message_opt_out where user_account_id = :u
                         order by channel, category""")
                .param("u", userId).query((rs, n) -> new OptOut(rs.getString(1), rs.getString(2))).list();
    }

    public void replaceOptOuts(UUID tenantId, UUID userId, List<OptOut> optOuts) {
        saas.jdbc().sql("delete from saas.message_opt_out where user_account_id = :u").param("u", userId).update();
        for (OptOut o : optOuts) {
            saas.jdbc().sql("""
                            insert into saas.message_opt_out (tenant_id, user_account_id, channel, category)
                            values (:t, :u, :c, :cat) on conflict do nothing""")
                    .param("t", tenantId).param("u", userId).param("c", o.channel()).param("cat", o.category())
                    .update();
        }
    }

    public boolean optedOut(UUID userId, String channel, String category) {
        return saas.jdbc().sql("""
                        select exists (select 1 from saas.message_opt_out where user_account_id = :u
                                          and channel = :c and category = :cat)""")
                .param("u", userId).param("c", channel).param("cat", category).query(Boolean.class).single();
    }

    // ---------------------------------------------------------------- jobs

    public List<Job> claim(String worker, int limit, int tenantCap) {
        return saas.jdbc().sql("select tenant_id, id, attempts, payload::text from saas.claim_jobs(:q, :w, :n, :cap)")
                .param("q", QUEUE).param("w", worker).param("n", limit).param("cap", tenantCap)
                .query((rs, n) -> new Job(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getString(4)))
                .list();
    }

    public void finishJob(UUID tenantId, UUID jobId, String state, String error) {
        saas.jdbc().sql("""
                        update saas.job set state = :s, finished_at = now(), last_error = :e
                         where tenant_id = :t and id = :id""")
                .param("s", state).param("e", error).param("t", tenantId).param("id", jobId).update();
    }

    /** The job runs again at {@code at}; {@code refund} gives the claim's attempt back (waiting is not failing). */
    public void retryJob(UUID tenantId, UUID jobId, Instant at, String error, boolean refund) {
        saas.jdbc().sql("""
                        update saas.job set state = 'READY', not_before = :at, last_error = :e,
                               attempts = case when :refund then greatest(attempts - 1, 0) else attempts end
                         where tenant_id = :t and id = :id""")
                .param("at", ts(at)).param("e", error).param("refund", refund).param("t", tenantId)
                .param("id", jobId).update();
    }

    // ---------------------------------------------------------------- mapping

    static Channel channel(ResultSet rs, int n) throws SQLException {
        return new Channel(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                rs.getString(5), rs.getBoolean(6), strings(rs.getArray(7)), strings(rs.getArray(8)),
                rs.getObject(9, LocalTime.class), rs.getObject(10, LocalTime.class), instant(rs.getTimestamp(11)));
    }

    static Message message(ResultSet rs, int n) throws SQLException {
        return new Message(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class),
                rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13),
                rs.getString(14), rs.getString(15), rs.getInt(16), rs.getString(17), instant(rs.getTimestamp(18)),
                instant(rs.getTimestamp(19)), instant(rs.getTimestamp(20)), instant(rs.getTimestamp(21)));
    }
}

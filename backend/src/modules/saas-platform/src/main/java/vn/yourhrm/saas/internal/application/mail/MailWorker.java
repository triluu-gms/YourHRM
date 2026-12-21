package vn.yourhrm.saas.internal.application.mail;

import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.ops.QuotaService;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.mail.MailStore;
import vn.yourhrm.saas.internal.infra.mail.MailStore.Job;
import vn.yourhrm.saas.internal.infra.mail.MailStore.Message;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService;
import vn.yourhrm.saas.internal.infra.mail.MailStore.Sender;
import vn.yourhrm.shared.common.delivery.EmailAttachments;
import vn.yourhrm.shared.common.entitlement.TenantLimits;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Sends the queued system e-mail ({@code mail.Send} jobs of queue {@code mail}, claimed with {@code saas.claim_jobs}:
 * fair share across tenants). Per message, in the tenant's context: over {@code quota.emails_per_minute} the job waits
 * a minute (attempt refunded); otherwise it is sent with the tenant's sender name and Reply-To, the message's content
 * is cleared and SENT is reported to Core. A transient failure retries with back-off; a permanent one, or the last
 * attempt ({@code yhrm.saas.mail.max-attempts}), is FAILED (job DEAD) and reported as such.
 */
@Component
public class MailWorker {

    private static final Logger log = LoggerFactory.getLogger(MailWorker.class);
    private static final int MAX_ERROR = 500;

    private final MailStore store;
    private final SaasMailService mail;
    private final ObjectProvider<MailTransport> transport;
    private final ObjectProvider<EmailAttachments> attachments;
    private final QuotaService quotas;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final String workerId = "mail-" + UUID.randomUUID().toString().substring(0, 8);
    private final int maxAttempts;
    private final Duration backoff;
    private final String defaultSender;
    private final ObjectProvider<WhiteLabelService> whiteLabel;

    public MailWorker(MailStore store, SaasMailService mail, ObjectProvider<MailTransport> transport,
            ObjectProvider<EmailAttachments> attachments, QuotaService quotas, JsonMapper json,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.mail.max-attempts:5}") int maxAttempts,
            @Value("${yhrm.saas.mail.backoff:30s}") Duration backoff,
            @Value("${yhrm.saas.mail.default-sender-name:YourHRM}") String defaultSender,
            ObjectProvider<WhiteLabelService> whiteLabel) {
        this.whiteLabel = whiteLabel;
        this.store = store;
        this.mail = mail;
        this.transport = transport;
        this.attachments = attachments;
        this.quotas = quotas;
        this.json = json;
        this.tx = new TransactionTemplate(tm);
        this.maxAttempts = maxAttempts;
        this.backoff = backoff;
        this.defaultSender = defaultSender;
    }

    /** Claims and sends up to {@code limit} messages; returns how many jobs were claimed. */
    public int sendOnce(int limit) {
        List<Job> jobs = call(() -> PlatformContext.call("mail-claim", () -> tx.execute(st -> store.claim(workerId,
                limit, 2))));
        for (Job job : jobs) {
            call(() -> TenantContext.callWith(new TenantContext(job.tenantId(), null, "mail", job.id().toString(),
                    null), () -> {
                        send(job);
                        return null;
                    }));
        }
        return jobs.size();
    }

    /** Sends until nothing is ready (tests, catching up). */
    public int drain(int limit) {
        int total = 0;
        int n;
        do {
            n = sendOnce(limit);
            total += n;
        } while (n > 0);
        return total;
    }

    private void send(Job job) {
        UUID tenant = job.tenantId();
        UUID mailId;
        try {
            JsonNode p = json.readTree(job.payload());
            mailId = UUID.fromString(p.path("mail_id").asString());
        } catch (RuntimeException e) {
            tx.executeWithoutResult(st -> store.deadJob(tenant, job.id(), "malformed mail.Send payload"));
            return;
        }
        record Prepared(Message message, Sender sender, boolean limited, String fromAddress) {
        }
        Prepared prep = tx.execute(st -> {
            Message m = store.message(mailId).orElse(null);
            if (m == null || !"QUEUED".equals(m.status())) {
                store.succeedJob(tenant, job.id());
                return null;
            }
            long quota = quotas.limit(TenantLimits.QUOTA_EMAILS_PER_MINUTE).orElse(Long.MAX_VALUE);
            if (store.sentLastMinute() >= quota) {
                store.retryJob(tenant, job.id(), Instant.now().plusSeconds(60), "rate limited ("
                        + quota + " per minute)", true);
                return new Prepared(m, null, true, null);
            }
            // white-label (BR-SAAS-029): the product name as default sender name, a verified domain as From
            WhiteLabelService wl = whiteLabel.getIfAvailable();
            String name = wl == null ? defaultSender : wl.productName().orElse(defaultSender);
            String fromAddress = wl == null ? null : wl.verifiedFromAddress().orElse(null);
            return new Prepared(m, mail.senderOrDefault(name), false, fromAddress);
        });
        if (prep == null || prep.limited()) {
            return;
        }
        Message m = prep.message();
        try {
            String name = null;
            String type = null;
            byte[] file = null;
            if (m.attachment() != null) {
                JsonNode a = json.readTree(m.attachment());
                name = a.path("fileName").asString();
                type = a.path("mediaType").asString();
                EmailAttachments source = attachments.getIfAvailable();
                if (source == null) {
                    throw new IllegalStateException("No attachment source available");
                }
                file = source.content(UUID.fromString(a.path("documentId").asString()));
                String sha = a.path("sha256").asString(null);
                if (sha != null && !sha.isBlank() && !sha.equalsIgnoreCase(sha256(file))) {
                    throw new MailTransport.PermanentFailure("attachment changed since it was queued", null);
                }
            }
            MailTransport t = transport.getIfAvailable();
            if (t == null) {
                throw new IllegalStateException("No mail transport");
            }
            String providerId = t.send(new MailTransport.OutgoingMail(prep.sender().displayName(),
                    prep.sender().replyTo(), m.toAddress(), m.subject(), m.body(), "HTML".equals(m.bodyFormat()),
                    name, type, file, prep.fromAddress()));
            tx.executeWithoutResult(st -> {
                store.finish(tenant, mailId, "SENT", providerId, null);
                store.succeedJob(tenant, job.id());
            });
            mail.report(m.deliveryId(), "SENT", providerId, null);
        } catch (Exception e) {
            String error = truncate(e.getClass().getSimpleName() + ": " + e.getMessage());
            boolean last = e instanceof MailTransport.PermanentFailure || job.attempts() >= maxAttempts;
            log.warn("E-mail {} of tenant {} failed (attempt {}{}): {}", mailId, tenant, job.attempts(),
                    last ? ", final" : "", e.getClass().getSimpleName());
            if (last) {
                tx.executeWithoutResult(st -> {
                    store.finish(tenant, mailId, "FAILED", null, error);
                    store.deadJob(tenant, job.id(), error);
                });
                mail.report(m.deliveryId(), "FAILED", null, error);
            } else {
                long factor = 1L << Math.min(Math.max(job.attempts() - 1, 0), 10);
                tx.executeWithoutResult(st -> {
                    store.attemptFailed(tenant, mailId, error);
                    store.retryJob(tenant, job.id(), Instant.now().plus(backoff.multipliedBy(factor)), error, false);
                });
            }
        }
    }

    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static String truncate(String s) {
        return s.length() > MAX_ERROR ? s.substring(0, MAX_ERROR) : s;
    }

    private static <T> T call(Callable<T> op) {
        try {
            return op.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

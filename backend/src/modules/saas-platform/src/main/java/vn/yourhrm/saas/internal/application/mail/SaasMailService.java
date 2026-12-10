package vn.yourhrm.saas.internal.application.mail;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.mail.MailStore;
import vn.yourhrm.saas.internal.infra.mail.MailStore.Sender;
import vn.yourhrm.shared.common.delivery.EmailDeliveryAdapter;
import vn.yourhrm.shared.common.delivery.EmailDeliveryReports;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * System e-mail under the tenant's name (BR-SAAS-066, US-SAAS-058): Core's notification centre hands an e-mail to the
 * SaaS adapter ({@link SaasEmailDeliveryAdapter}), which queues it here ({@code saas.mail_message} plus a pointer
 * job {@code mail.Send} on queue {@code mail}); {@link MailWorker} sends it through the {@link MailTransport} with the
 * tenant's sender identity, within the tenant's {@code quota.emails_per_minute}, and reports SENT / FAILED / BOUNCED
 * back to Core ({@link EmailDeliveryReports}). Attachments: only what Core let through (the payslip exception).
 */
@Service
public class SaasMailService {

    private static final Logger log = LoggerFactory.getLogger(SaasMailService.class);

    public record SenderView(String displayName, String replyTo, boolean configured, String from) {
    }

    private final MailStore store;
    private final JsonMapper json;
    private final ObjectProvider<EmailDeliveryReports> reports;
    private final PlatformAudit audit;
    private final String from;
    private final TransactionTemplate platformTx;

    public SaasMailService(MailStore store, JsonMapper json, ObjectProvider<EmailDeliveryReports> reports,
            PlatformAudit audit, @org.springframework.beans.factory.annotation.Value(
                    "${yhrm.saas.mail.from:no-reply@yourhrm.vn}") String from,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm) {
        this.store = store;
        this.platformTx = new TransactionTemplate(platformTm);
        this.json = json;
        this.reports = reports;
        this.audit = audit;
        this.from = from;
    }

    /** Queues one e-mail for the bound tenant; returns the job id. */
    @SaasTransactional
    public UUID enqueue(UUID deliveryId, String to, String subject, String body, String bodyFormat,
            EmailDeliveryAdapter.Attachment attachment) {
        UUID tenant = TenantContext.current().tenantId();
        if (to == null || to.isBlank() || body == null) {
            throw ApiException.unprocessable("invalid-mail", "An e-mail needs a recipient and a body");
        }
        String attachmentJson = null;
        if (attachment != null) {
            if (!"application/pdf".equals(attachment.mediaType())) {
                throw ApiException.unprocessable("attachment-not-allowed",
                        "Only the protected payslip PDF may be attached (BR-CORE-074)");
            }
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("documentId", attachment.documentId().toString());
            a.put("fileName", attachment.fileName());
            a.put("mediaType", attachment.mediaType());
            a.put("sha256", attachment.sha256());
            attachmentJson = json.writeValueAsString(a);
        }
        return store.enqueue(tenant, Ids.newId(), deliveryId, to.strip(), mask(to.strip()),
                subject == null ? "" : subject, body, "HTML".equals(bodyFormat) ? "HTML" : "TEXT", attachmentJson);
    }

    // ---------------------------------------------------------------- sender identity

    @SaasTransactional(readOnly = true)
    public SenderView sender() {
        return store.sender().map(s -> new SenderView(s.displayName(), s.replyTo(), true, from))
                .orElse(new SenderView(null, null, false, from));
    }

    @SaasTransactional
    public SenderView saveSender(String displayName, String replyTo) {
        if (displayName == null || displayName.isBlank() || displayName.strip().length() > 100
                || displayName.matches(".*[<>\"@\\r\\n].*")) {
            throw ApiException.unprocessable("invalid-sender-name",
                    "The sender name is 1..100 characters without < > \" @ or line breaks");
        }
        String reply = replyTo == null || replyTo.isBlank() ? null : replyTo.strip();
        if (reply != null && !reply.matches("^[^@\\s<>\"]+@[^@\\s<>\"]+\\.[^@\\s<>\"]+$")) {
            throw ApiException.unprocessable("invalid-reply-to", "Reply-To must be an e-mail address");
        }
        store.saveSender(TenantContext.current().tenantId(), displayName.strip(), reply,
                TenantContext.current().userAccountId());
        return sender();
    }

    /** The sender of the bound tenant (default: the platform name). */
    Sender senderOrDefault(String defaultName) {
        return store.sender().orElse(new Sender(defaultName, null, null, null));
    }

    // ---------------------------------------------------------------- job monitor

    /** The tenant retried a mail.Send job: its FAILED message is QUEUED again. */
    public void requeue(UUID jobId) {
        store.requeueByJob(TenantContext.current().tenantId(), jobId);
    }

    /** The tenant cancelled a mail.Send job: the message is CANCELLED and Core told it failed (after commit). */
    public void cancelled(UUID jobId) {
        TenantContext ctx = TenantContext.current();
        store.cancelByJob(ctx.tenantId(), jobId).ifPresent(delivery -> {
            Runnable r = () -> TenantContext.runWith(ctx, () -> report(delivery, "FAILED", null,
                    "cancelled by the tenant"));
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                r.run();
                            }
                        });
            } else {
                r.run();
            }
        });
    }

    // ---------------------------------------------------------------- status reports

    /** Reports to Core in the bound tenant's context; best effort (the mail state is already recorded here). */
    void report(UUID deliveryId, String status, String providerMessageId, String error) {
        if (deliveryId == null) {
            return;
        }
        EmailDeliveryReports r = reports.getIfAvailable();
        if (r == null) {
            return;
        }
        try {
            r.report(deliveryId, status, providerMessageId, error);
        } catch (RuntimeException e) {
            log.warn("Delivery status {} of {} not recorded by Core: {}", status, deliveryId, e.toString());
        }
    }

    /** A bounce from the relay (operator / relay integration): BOUNCED here and in Core. */
    public boolean bounced(String providerMessageId, String reason) {
        MailStore.Bounce b = platformTx.execute(st -> bounce(providerMessageId, reason));
        if (b == null) {
            return false;
        }
        TenantContext.runWith(new TenantContext(b.tenantId(), null, "mail-bounce", null, null),
                () -> report(b.deliveryId(), "BOUNCED", providerMessageId, reason));
        return true;
    }

    private MailStore.Bounce bounce(String providerMessageId, String reason) {
        if (providerMessageId == null || providerMessageId.isBlank()) {
            throw ApiException.unprocessable("provider-message-id-required", "providerMessageId is required");
        }
        String why = reason == null || reason.isBlank() ? "bounced" : reason.strip();
        MailStore.Bounce b = store.markBounced(providerMessageId.strip(), why).orElse(null);
        if (b != null) {
            audit.append(b.tenantId(), "mail.Bounced", Map.of("mailId", b.id().toString(), "reason", why));
        }
        return b;
    }

    static String mask(String email) {
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        return email.charAt(0) + "***" + email.substring(at);
    }
}

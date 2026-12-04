package vn.yourhrm.payroll.internal.application.payslip;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Attachment;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher.Subject;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipDeliveryStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipDeliveryStore.Delivery;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipDeliveryStore.NewDelivery;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPdf;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPreferenceStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPreferenceStore.Preference;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore.Payslip;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Delivery of a published payslip to the employee (US-PAY-094/096, BR-PAY-102/103, decision P15-04), through Core
 * notifications (one in-app item, plus the e-mail when the channel is e-mail):
 * <ul>
 *   <li>channel {@code ESS_ONLY}: in-app only ({@link PayslipNotifications#PUBLISHED_ESS}), no delivery row;</li>
 *   <li>a password set, a rendered PDF and attachments enabled for the legal entity
 *       ({@link PayslipSettings#EMAIL_ATTACHMENT}): the PDF is protected with the employee's own password (AES-256,
 *       decrypted in memory only for this), stored as a RESTRICTED {@code PAY_PAYSLIP_EMAIL} document and attached
 *       ({@link PayslipNotifications#EMAILED}); delivery {@code EMAIL_PDF};</li>
 *   <li>otherwise a notice with the ESS deep link ({@link PayslipNotifications#PUBLISHED}); delivery
 *       {@code EMAIL_LINK}.</li>
 * </ul>
 * The delivery row records the attempt (QUEUED = handed to Core, which queues the e-mail and tracks its transport
 * status in its delivery monitor; FAILED with an error code), the notification, the attachment's document and hash and
 * which password version encrypted it (never the value). Each send and resend is audited. Nobody to notify (no user
 * linked to the employment) is reported to the caller, which marks the payslip to be printed.
 */
@Service
public class PayslipDelivery {

    public enum Outcome {
        NOTIFIED, NO_RECIPIENT, FAILED
    }

    /** A delivery attempt as listed to C&B (no password, no e-mail address). */
    public record DeliveryView(UUID id, String channel, int attemptNo, String status, Instant sentAt,
            String errorCode, UUID notificationId, UUID attachmentDocumentId, String attachmentSha256,
            Instant passwordSetAtUsed, Instant createdAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(PayslipDelivery.class);
    static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");
    static final DateTimeFormatter FILE_MONTH = DateTimeFormatter.ofPattern("yyyy-MM");

    private final PayslipStore payslips;
    private final PayslipDeliveryStore deliveries;
    private final PayslipPreferenceStore preferences;
    private final PayslipSettings settings;
    private final PayslipService service;
    private final PayPiiCipher cipher;
    private final Notifications notifications;
    private final ObjectProvider<Documents> documents;
    private final ObjectProvider<AuditLog> audit;
    private final TransactionTemplate tx;

    PayslipDelivery(PayslipStore payslips, PayslipDeliveryStore deliveries, PayslipPreferenceStore preferences,
            PayslipSettings settings, PayslipService service, PayPiiCipher cipher, Notifications notifications,
            ObjectProvider<Documents> documents, ObjectProvider<AuditLog> audit,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.payslips = payslips;
        this.deliveries = deliveries;
        this.preferences = preferences;
        this.settings = settings;
        this.service = service;
        this.cipher = cipher;
        this.notifications = notifications;
        this.documents = documents;
        this.audit = audit;
        this.tx = new TransactionTemplate(payTm);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ============================================================================================ C&B actions

    /** Sends a published payslip again (a new attempt, audited as a resend); needs {@code pay.payslip.send}. */
    public DeliveryView resend(UUID payslipId) {
        Payslip p = tx.execute(s -> service.visible(payslipId, PayrollPermissions.PAYSLIP_SEND));
        if (!"PUBLISHED".equals(p.status())) {
            throw ApiException.conflict("payslip-not-published", "Only a published payslip can be sent again");
        }
        Outcome o = deliver(p, true);
        if (o == Outcome.NO_RECIPIENT) {
            throw ApiException.unprocessable("payslip-no-recipient",
                    "No user account is linked to the employee: print the payslip instead");
        }
        return tx.execute(s -> {
            List<Delivery> all = deliveries.ofPayslip(payslipId);
            return view(all.get(all.size() - 1));
        });
    }

    @PayTransactional(readOnly = true)
    public List<DeliveryView> deliveries(UUID payslipId) {
        service.visible(payslipId, PayrollPermissions.PAYSLIP_VIEW);
        return deliveries.ofPayslip(payslipId).stream().map(PayslipDelivery::view).toList();
    }

    // ============================================================================================== delivery

    /** Notifies the employee of the published payslip {@code p}, by their channel; see the class comment. */
    Outcome deliver(Payslip p, boolean resend) {
        Preference pref = tx.execute(s -> preferences.find(p.personId(), false).orElse(null));
        int attempt = tx.execute(s -> deliveries.emailAttempts(p.id())) + 1;
        String dedupe = "pay-payslip:" + p.id() + ":" + attempt;
        Map<String, Object> payload = Map.of("period", MONTH.format(p.periodMonth()));
        if (pref != null && "ESS_ONLY".equals(pref.channel())) {
            Notifications.SendResult r = notifications.send(new SendRequest(PayslipNotifications.PUBLISHED_ESS, "pay",
                    recipients(p), payload, "pay.payslip", p.id(), deepLink(p), dedupe, null));
            return reached(r) ? Outcome.NOTIFIED : Outcome.NO_RECIPIENT;
        }
        boolean attach = pref != null && pref.passwordSet() && p.documentId() != null
                && settings.attachmentEnabled(p.legalEntityId(), p.periodMonth());
        String channel = attach ? "EMAIL_PDF" : "EMAIL_LINK";
        UUID documentId = null;
        String sha = null;
        try {
            Notifications.SendResult r;
            if (attach) {
                Documents docs = documents.getObject();
                byte[] pdf = docs.content(p.documentId(), 1);
                String password = cipher.decrypt(Subject.person(TenantContext.current().tenantId(), p.personId()),
                        "pdf_password", pref.passwordEnc(), pref.keyVersion());
                byte[] protectedPdf = PayslipPdf.encrypt(pdf, password);
                sha = sha256(protectedPdf);
                String fileName = "phieu-luong-" + FILE_MONTH.format(p.periodMonth())
                        + (p.employeeNo() == null ? "" : "-" + p.employeeNo()) + ".pdf";
                Documents.DocumentView stored = docs.storeProduced(new Documents.Upload(PayslipDocuments.EMAIL_DOC,
                        p.id(), p.legalEntityId(), p.personId(), "Phiếu lương " + MONTH.format(p.periodMonth())
                                + " (e-mail)", null, fileName, "application/pdf", protectedPdf));
                documentId = stored.id();
                r = notifications.send(new SendRequest(PayslipNotifications.EMAILED, "pay", recipients(p), payload,
                        "pay.payslip", p.id(), deepLink(p), dedupe,
                        new Attachment(documentId, fileName, "application/pdf", sha, true)));
            } else {
                r = notifications.send(new SendRequest(PayslipNotifications.PUBLISHED, "pay", recipients(p), payload,
                        "pay.payslip", p.id(), deepLink(p), dedupe, null));
            }
            if (!reached(r)) {
                record(p, new NewDelivery(p.id(), channel, sha, attach ? pref.passwordSetAt() : null, documentId,
                        null, "FAILED", "no-recipient"), resend);
                return Outcome.NO_RECIPIENT;
            }
            UUID notification = r.notificationIds().isEmpty() ? null : r.notificationIds().get(0);
            record(p, new NewDelivery(p.id(), channel, sha, attach ? pref.passwordSetAt() : null, documentId,
                    notification, "QUEUED", null), resend);
            return Outcome.NOTIFIED;
        } catch (RuntimeException e) {
            // never the password: only the failure's type
            log.warn("Payslip {} could not be e-mailed ({})", p.id(), e.getClass().getSimpleName());
            String code = e instanceof ApiException a ? a.code() : "delivery-error";
            record(p, new NewDelivery(p.id(), channel, null, null, null, null, "FAILED", code), resend);
            return Outcome.FAILED;
        }
    }

    private void record(Payslip p, NewDelivery d, boolean resend) {
        tx.executeWithoutResult(s -> {
            UUID id = deliveries.insert(d);
            AuditLog a = audit.getIfAvailable();
            if (a != null) {
                a.record(new AuditLog.BusinessAction(resend ? "PAYSLIP_RESEND" : "PAYSLIP_SEND", "pay",
                        "payslip_delivery", id, p.legalEntityId(), details(p, d)));
            }
        });
    }

    private static Map<String, String> details(Payslip p, NewDelivery d) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("payslipId", p.id().toString());
        m.put("channel", d.channel());
        m.put("status", d.status());
        if (d.attachmentDocumentId() != null) {
            m.put("attachmentDocumentId", d.attachmentDocumentId().toString());
            m.put("attachmentSha256", d.attachmentSha256());
        }
        if (d.errorCode() != null) {
            m.put("error", d.errorCode());
        }
        return m;
    }

    static Recipients recipients(Payslip p) {
        return new Recipients(null, List.of(Audience.employee(p.employmentId())));
    }

    static boolean reached(Notifications.SendResult r) {
        return !r.notificationIds().isEmpty() || !r.deduplicated().isEmpty();
    }

    static String deepLink(Payslip p) {
        return "/ess/payroll/payslips/" + p.id();
    }

    static DeliveryView view(Delivery d) {
        return new DeliveryView(d.id(), d.channel(), d.attemptNo(), d.status(), d.sentAt(), d.errorCode(),
                d.notificationId(), d.attachmentDocumentId(), d.attachmentSha256(), d.passwordSetAtUsed(),
                d.createdAt());
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

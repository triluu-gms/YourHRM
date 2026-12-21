package vn.yourhrm.saas.internal.application.billing;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.mail.SaasMailService;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The e-mails of the billing (invoice issued, dunning, trial, ownership transfer, BR-SAAS-014..020): each one is a
 * {@code saas.billing_notice} row (kind, masked recipient, outcome) written in the caller's platform transaction, and
 * after its commit the message is queued on the tenant's mail queue ({@link SaasMailService}, tenant-named sender).
 * A notice without a recipient is SKIPPED; a mail queue failure marks it FAILED and never undoes the billing change.
 */
@Component
public class BillingNotices {

    private static final Logger log = LoggerFactory.getLogger(BillingNotices.class);

    private final PlatformDb db;
    private final SaasMailService mail;
    private final TransactionTemplate platformTx;

    public BillingNotices(PlatformDb db, SaasMailService mail,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm) {
        this.db = db;
        this.mail = mail;
        this.platformTx = new TransactionTemplate(platformTm);
        this.platformTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Records the notice and queues the e-mail once the caller's transaction commits; returns the notice id. */
    public UUID send(UUID tenantId, String kind, UUID refId, String to, String subject, String body) {
        UUID id = Ids.newId();
        boolean skip = to == null || to.isBlank();
        db.jdbc().sql("""
                        insert into saas.billing_notice (tenant_id, id, kind, ref_id, to_masked, subject, status)
                        values (:t, :id, :kind, :ref, :to, :subject, :status)""")
                .param("t", tenantId).param("id", id).param("kind", kind).param("ref", refId)
                .param("to", skip ? null : mask(to.strip())).param("subject", subject)
                .param("status", skip ? "SKIPPED" : "QUEUED")
                .update();
        if (skip) {
            return id;
        }
        Runnable deliver = () -> deliver(tenantId, id, to.strip(), subject, body);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deliver.run();
                }
            });
        } else {
            deliver.run();
        }
        return id;
    }

    private void deliver(UUID tenantId, UUID noticeId, String to, String subject, String body) {
        String status = "SENT";
        String error = null;
        try {
            TenantContext ctx = new TenantContext(tenantId, null, null, Ids.newId().toString(), null);
            TenantContext.callWith(ctx, () -> mail.enqueue(null, to, subject, body, "TEXT", null));
        } catch (Exception e) {
            status = "FAILED";
            error = e.getMessage();
            log.warn("Billing notice {} of tenant {} could not be queued", noticeId, tenantId, e);
        }
        String s = status;
        String err = error;
        try {
            platformTx.executeWithoutResult(tx -> db.jdbc().sql("""
                            update saas.billing_notice set status = :s, error = :e,
                                   sent_at = case when :s = 'SENT' then now() end
                             where tenant_id = :t and id = :id""")
                    .param("s", s).param("e", err).param("t", tenantId).param("id", noticeId).update());
        } catch (RuntimeException e) {
            log.warn("Outcome of billing notice {} not recorded", noticeId, e);
        }
    }

    static String mask(String email) {
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        return email.charAt(0) + "***" + email.substring(at);
    }
}

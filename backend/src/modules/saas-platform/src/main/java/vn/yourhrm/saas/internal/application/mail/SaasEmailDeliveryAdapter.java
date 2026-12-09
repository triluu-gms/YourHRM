package vn.yourhrm.saas.internal.application.mail;

import java.util.UUID;
import vn.yourhrm.shared.common.delivery.EmailDeliveryAdapter;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The SaaS e-mail delivery adapter Core's notification centre calls after commit (BR-CORE-070, BR-SAAS-066): queues
 * the e-mail for {@link MailWorker}. Registered by {@link MailConfiguration} unless {@code yhrm.saas.mail.enabled=false}
 * (the integration tests keep their recording stand-in).
 */
class SaasEmailDeliveryAdapter implements EmailDeliveryAdapter {

    private final SaasMailService mail;

    SaasEmailDeliveryAdapter(SaasMailService mail) {
        this.mail = mail;
    }

    @Override
    public UUID enqueue(UUID tenantId, UUID deliveryId, String toAddress, String subject, String body,
            String bodyFormat, Attachment attachment) {
        if (TenantContext.optional().map(c -> c.tenantId().equals(tenantId)).orElse(false)) {
            return mail.enqueue(deliveryId, toAddress, subject, body, bodyFormat, attachment);
        }
        UUID[] job = new UUID[1];
        TenantContext.runWith(new TenantContext(tenantId, null, "mail-enqueue", null, null),
                () -> job[0] = mail.enqueue(deliveryId, toAddress, subject, body, bodyFormat, attachment));
        return job[0];
    }
}

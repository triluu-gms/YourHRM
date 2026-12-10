package vn.yourhrm.shared.common.delivery;

import java.util.UUID;

/**
 * Where the SaaS e-mail delivery adapter reports the outcome of each delivery (BR-SAAS-066, US-SAAS-058): Core's
 * notification centre implements it ({@code core.api.NotificationDeliveryStatus}). Called in the tenant's
 * {@code TenantContext}.
 */
public interface EmailDeliveryReports {

    /**
     * @param status            SENT, DELIVERED, OPENED, FAILED or BOUNCED
     * @param providerMessageId the provider's id, when known
     * @param error             failure / bounce reason
     */
    void report(UUID deliveryId, String status, String providerMessageId, String error);
}

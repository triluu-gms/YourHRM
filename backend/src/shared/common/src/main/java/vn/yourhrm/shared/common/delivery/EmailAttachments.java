package vn.yourhrm.shared.common.delivery;

import java.util.UUID;

/**
 * The bytes of an e-mail attachment (the payslip exception, BR-CORE-074, R2-17), read by the SaaS e-mail adapter
 * just before sending. Implemented by Core's document service; called in the tenant's {@code TenantContext}. The file
 * is already encrypted by its producer.
 */
public interface EmailAttachments {

    /** The current clean version of document {@code documentId}. */
    byte[] content(UUID documentId);
}

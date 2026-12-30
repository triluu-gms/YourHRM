package vn.yourhrm.shared.common.delivery;

import java.util.Set;
import java.util.UUID;

/**
 * SPI of the SaaS delivery adapter for the Phase-2 messaging channels SMS (brandname), ZALO_ZNS and PUSH
 * (BR-SAAS-066), implemented by the SaaS module like {@link EmailDeliveryAdapter}. The Tenant Admin chooses per
 * channel which notification events it carries; Core asks {@link #channelsFor} while it records a notification,
 * writes one {@code core.notification_delivery} per channel and hands it over after commit. The adapter reports the
 * later outcome through {@link EmailDeliveryReports} (SENT, DELIVERED, FAILED or SUPPRESSED). Without an
 * implementation Core sends IN_APP / EMAIL only.
 */
public interface MessageDeliveryAdapter {

    /** The channels (SMS, ZALO_ZNS, PUSH) the tenant has switched on for {@code eventCode}; empty = none. */
    Set<String> channelsFor(UUID tenantId, String eventCode);

    /**
     * Queues one message.
     *
     * @param deliveryId {@code core.notification_delivery.id}, echoed back in status reports
     * @return the adapter's job id, or the reason the message was suppressed at once (Core records SUPPRESSED)
     */
    Enqueued enqueue(UUID tenantId, UUID deliveryId, Message message);

    /**
     * What Core knows of the notification. The recipient's phone number is never passed: the adapter resolves it at
     * send time ({@link ContactPhones}, D-dev4-11). {@code title} is the rendered in-app title (no sensitive value or
     * amount, BR-CORE-074); the adapter decides what each channel may carry (push carries a generic text only,
     * D-dev4-09).
     *
     * @param mandatory the user may not switch the notification's category off (opt-out does not apply)
     */
    record Message(String channel, UUID recipientUserId, UUID employmentId, String locale, String eventCode,
            String category, boolean mandatory, String title, String deepLink) {
    }

    /** {@code jobId} when queued, else {@code suppressedReason}. */
    record Enqueued(UUID jobId, String suppressedReason) {

        public static Enqueued queued(UUID jobId) {
            return new Enqueued(jobId, null);
        }

        public static Enqueued suppressed(String reason) {
            return new Enqueued(null, reason);
        }
    }
}

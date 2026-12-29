package vn.yourhrm.saas.internal.application.messaging;

import java.util.List;
import java.util.Map;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Field;

/**
 * A provider of one messaging channel (BR-SAAS-066): an SMS brandname gateway, a Zalo ZNS gateway or a push service.
 * Providers are Spring beans; Phase 2 ships simulated providers only (live gateways need a contract and the
 * brandname / OA registration of each tenant, like the connectors of D-dev4-15).
 */
public interface MessagingProvider {

    /**
     * @param channel       SMS, ZALO_ZNS or PUSH
     * @param dataResidency VN or OUTSIDE_VN: an SMS / ZNS provider outside Vietnam is refused (the number is personal
     *                      data); a push service abroad receives a generic text only (D-dev4-09)
     * @param simulated     sends nothing outside YourHRM
     */
    record Descriptor(String code, String channel, String nameVi, String nameEn, boolean simulated,
            String dataResidency, List<Field> credentialFields) {
    }

    /**
     * One message to one destination.
     *
     * @param to          phone number (SMS / ZNS) or device token (PUSH)
     * @param senderName  brandname / OA id; null for push
     * @param credentials decrypted provider secrets, in memory only
     */
    record Outgoing(String to, String senderName, String title, String text, String deepLink,
            Map<String, String> credentials) {
    }

    /** A failure that retrying cannot fix (invalid number, revoked token, rejected brandname). */
    class PermanentFailure extends RuntimeException {

        public PermanentFailure(String message) {
            super(message);
        }
    }

    Descriptor descriptor();

    /** Sends; returns the provider's message id. Throws on failure ({@link PermanentFailure} when final). */
    String send(Outgoing message);
}

package vn.yourhrm.saas.api;

import java.util.UUID;

/**
 * Sends one transactional SMS to one number through the SMS brandname channel (BR-SAAS-066; D-dev1-15: the sign-up
 * OTP of Dev1). Only OTP and TRANSACTIONAL texts are accepted; a promotional text is refused (Decree 91/2020
 * [verify-legal]). With a tenant the message goes through the tenant's SMS channel and its queue (OTP is exempt from
 * the sending window); without one (sign-up, before the tenant exists) it goes at once through the platform's own
 * sender. The number is never stored in clear and is masked in logs.
 */
public interface SmsSender {

    String OTP = "OTP";
    String TRANSACTIONAL = "TRANSACTIONAL";

    /**
     * @param tenantId null = the platform sender (no tenant yet)
     * @param purpose  {@link #OTP} or {@link #TRANSACTIONAL}
     * @param text     the rendered text (at most 320 characters); never personal data beyond what the text needs
     */
    record Sms(UUID tenantId, String phone, String purpose, String text) {
    }

    /**
     * @param status QUEUED (tenant channel), SENT (platform sender), SUPPRESSED or FAILED
     * @param reason why it was suppressed or failed, else null
     */
    record Result(UUID messageId, String status, String reason) {
    }

    Result send(Sms sms);
}

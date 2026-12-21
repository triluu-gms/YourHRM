package vn.yourhrm.shared.common.delivery;

import java.util.Optional;
import java.util.UUID;

/**
 * The mobile number of one recipient for SMS / Zalo ZNS notifications (BR-SAAS-066, D-dev4-11). People implements it
 * (the primary mobile contact of the employment's person; PM assigns the work); it is declared here because SaaS may
 * not depend on People. It answers one recipient at a time, never a list. Called under the tenant context of the
 * caller. The number is pii:P2: SaaS hands it to the messaging provider at send time and does not keep it. Without an
 * implementation SaaS registers a stand-in that knows no number, and SMS / ZNS deliveries are SUPPRESSED with the
 * reason recorded.
 */
public interface ContactPhones {

    /** The recipient's mobile number (E.164 or national form), empty when none is known. */
    Optional<String> mobile(UUID tenantId, UUID employmentId);
}

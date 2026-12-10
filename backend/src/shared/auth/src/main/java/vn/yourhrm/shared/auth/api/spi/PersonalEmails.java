package vn.yourhrm.shared.auth.api.spi;

import java.util.Optional;
import java.util.UUID;

/**
 * The personal e-mail of a person, recorded at offboarding for the former-employee e-mail OTP login (OD-8,
 * BR-SAAS-045, US-SAAS-027). Implemented by People ({@code hr.person_contact} PERSONAL_EMAIL, primary); declared here
 * because SaaS may not depend on People. Called under the tenant context of the caller. The address is pii:P2: the
 * caller hands it to the identity provider and never stores or logs it.
 */
public interface PersonalEmails {

    Optional<String> primaryPersonalEmail(UUID tenantId, UUID personId);
}

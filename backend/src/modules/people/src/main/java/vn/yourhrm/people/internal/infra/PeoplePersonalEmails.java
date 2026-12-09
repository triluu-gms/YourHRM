package vn.yourhrm.people.internal.infra;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.auth.api.spi.PersonalEmails;

/**
 * People's implementation of the personal e-mail SPI (OD-8, US-SAAS-027): the person's primary PERSONAL_EMAIL contact
 * ({@code hr.person_contact}, recorded at offboarding by the separation stream). SaaS hands it to Keycloak for the
 * former employee's e-mail OTP login; it is never stored in {@code saas}. Read-only People transaction on People's
 * pool, under the caller's tenant context.
 */
@Component
@HrTransactional(readOnly = true)
public class PeoplePersonalEmails implements PersonalEmails {

    private final HrDb db;

    public PeoplePersonalEmails(HrDb db) {
        this.db = db;
    }

    @Override
    public Optional<String> primaryPersonalEmail(UUID tenantId, UUID personId) {
        if (personId == null) {
            return Optional.empty();
        }
        return db.jdbc().sql("""
                        select contact_value from hr.person_contact where tenant_id = :t and person_id = :p
                           and contact_type = 'PERSONAL_EMAIL' and is_primary""")
                .param("t", tenantId).param("p", personId).query(String.class).optional();
    }
}

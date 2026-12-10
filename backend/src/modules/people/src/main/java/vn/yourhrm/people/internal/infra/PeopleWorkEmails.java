package vn.yourhrm.people.internal.infra;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.auth.api.spi.WorkEmails;

/**
 * People's implementation of the work e-mail SPI (BR-CORE-030, P-04): the person's WORK_EMAIL contact in
 * {@code hr.person_contact}, the primary one first. Core uses it as the login of the user account it provisions on
 * {@code people.EmployeeHired}. Read-only People transaction on People's pool, under the caller's tenant context.
 */
@Component
@HrTransactional(readOnly = true)
public class PeopleWorkEmails implements WorkEmails {

    private final HrDb db;

    public PeopleWorkEmails(HrDb db) {
        this.db = db;
    }

    @Override
    public Optional<String> workEmail(UUID tenantId, UUID personId) {
        if (personId == null) {
            return Optional.empty();
        }
        return db.jdbc().sql("""
                        select contact_value from hr.person_contact where tenant_id = :t and person_id = :p
                           and contact_type = 'WORK_EMAIL'
                         order by is_primary desc, created_at limit 1""")
                .param("t", tenantId).param("p", personId).query(String.class).optional();
    }
}

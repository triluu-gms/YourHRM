package vn.yourhrm.people.internal.application.person;

import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.StatutoryIdentities;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.PiiCipher;
import vn.yourhrm.people.internal.infra.PiiCipher.Subject;
import vn.yourhrm.shared.auth.api.SensitiveDataAccess;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link StatutoryIdentities}: {@code hr.person} with its P3 identifiers decrypted under the person's subject key, one
 * sensitive-read audit record per person revealed (purpose and legal entity of the calling declaration).
 */
@Service
class StatutoryIdentityLookup implements StatutoryIdentities {

    private final HrDb db;
    private final PiiCipher cipher;
    private final SensitiveDataAccess sensitive;

    StatutoryIdentityLookup(HrDb db, PiiCipher cipher, SensitiveDataAccess sensitive) {
        this.db = db;
        this.cipher = cipher;
        this.sensitive = sensitive;
    }

    @Override
    @HrTransactional(readOnly = true)
    public Map<UUID, Identity> identities(Collection<UUID> personIds, String purpose, UUID legalEntityId) {
        Map<UUID, Identity> out = new LinkedHashMap<>();
        if (personIds == null || personIds.isEmpty()) {
            return out;
        }
        UUID t = TenantContext.current().tenantId();
        List<Identity> rows = db.jdbc().sql("""
                        select id, full_name, birth_date, gender_code, nationality_code, national_id_type,
                               national_id_enc, si_number_enc, tax_code_enc, hi_facility_code, subject_key_version
                          from hr.person
                         where tenant_id = :t and id in (:ids) and not is_anonymised""")
                .param("t", t).param("ids", List.copyOf(personIds))
                .query((rs, n) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    int key = rs.getInt("subject_key_version");
                    Subject s = Subject.person(t, id);
                    return new Identity(id, rs.getString("full_name"), rs.getObject("birth_date", LocalDate.class),
                            rs.getString("gender_code"), rs.getString("nationality_code"),
                            rs.getString("national_id_type"),
                            cipher.decrypt(s, "national_id", rs.getBytes("national_id_enc"), key),
                            cipher.decrypt(s, "si_number", rs.getBytes("si_number_enc"), key),
                            cipher.decrypt(s, "tax_code", rs.getBytes("tax_code_enc"), key),
                            rs.getString("hi_facility_code"));
                })
                .list();
        for (Identity i : rows) {
            out.put(i.personId(), i);
            sensitive.recordSensitiveRead(PeoplePermissions.PERSON_VIEW_SENSITIVE, "hr.person", i.personId(),
                    legalEntityId);
        }
        return out;
    }
}

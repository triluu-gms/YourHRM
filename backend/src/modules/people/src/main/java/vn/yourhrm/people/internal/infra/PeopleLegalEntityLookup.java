package vn.yourhrm.people.internal.infra;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.auth.api.spi.LegalEntityLookup;

/** Legal entity of an employment, for entitlement checks per legal entity (BR-SAAS-008); T&amp;A and Payroll endpoints addressed by an employment name it too. */
@Component
class PeopleLegalEntityLookup implements LegalEntityLookup {

    private static final Map<String, String> SQL = Map.of(
            "hr.employment", "select legal_entity_id from hr.employment where id = :id");

    private final HrDb db;

    PeopleLegalEntityLookup(HrDb db) {
        this.db = db;
    }

    @Override
    public Set<String> kinds() {
        return SQL.keySet();
    }

    @Override
    @HrTransactional(readOnly = true)
    public Optional<UUID> legalEntityOf(String kind, UUID id) {
        String sql = SQL.get(kind);
        if (sql == null) {
            throw new IllegalArgumentException("Unknown record kind " + kind);
        }
        return db.jdbc().sql(sql).param("id", id).query(UUID.class).optional();
    }
}

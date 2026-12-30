package vn.yourhrm.attendance.internal.infra;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.auth.api.spi.LegalEntityLookup;

/** Legal entity of an attendance period or result, for entitlement checks per legal entity (BR-SAAS-008). */
@Component
class AttendanceLegalEntityLookup implements LegalEntityLookup {

    private static final Map<String, String> SQL = Map.of(
            "att.period", "select legal_entity_id from att.attendance_period where id = :id",
            "att.result", """
                    select p.legal_entity_id from att.attendance_result r
                      join att.attendance_period p on p.tenant_id = r.tenant_id and p.id = r.period_id
                     where r.id = :id""");

    private final AttDb db;

    AttendanceLegalEntityLookup(AttDb db) {
        this.db = db;
    }

    @Override
    public Set<String> kinds() {
        return SQL.keySet();
    }

    @Override
    @AttTransactional(readOnly = true)
    public Optional<UUID> legalEntityOf(String kind, UUID id) {
        String sql = SQL.get(kind);
        if (sql == null) {
            throw new IllegalArgumentException("Unknown record kind " + kind);
        }
        return db.jdbc().sql(sql).param("id", id).query(UUID.class).optional();
    }
}

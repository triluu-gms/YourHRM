package vn.yourhrm.payroll.internal.infra;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.auth.api.spi.LegalEntityLookup;

/** Legal entity of a payroll run or pay group, for entitlement checks per legal entity (BR-SAAS-008). */
@Component
class PayrollLegalEntityLookup implements LegalEntityLookup {

    private static final Map<String, String> SQL = Map.of(
            "pay.run", "select legal_entity_id from pay.payroll_run where id = :id",
            "pay.pay-group", "select legal_entity_id from pay.pay_group where id = :id");

    private final PayDb db;

    PayrollLegalEntityLookup(PayDb db) {
        this.db = db;
    }

    @Override
    public Set<String> kinds() {
        return SQL.keySet();
    }

    @Override
    @PayTransactional(readOnly = true)
    public Optional<UUID> legalEntityOf(String kind, UUID id) {
        String sql = SQL.get(kind);
        if (sql == null) {
            throw new IllegalArgumentException("Unknown record kind " + kind);
        }
        return db.jdbc().sql(sql).param("id", id).query(UUID.class).optional();
    }
}

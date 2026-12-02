package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link LegalEntityProfiles}: {@code core.legal_entity_version} in force on a date. Each read runs in its own
 * transaction, so a caller in another module's transaction still sees the tenant's rows.
 */
@Service
class LegalEntityProfileDirectory implements LegalEntityProfiles {

    private final JdbcClient jdbc;

    LegalEntityProfileDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<Profile> asOf(UUID legalEntityId, LocalDate date) {
        return jdbc.sql("""
                        select l.id, l.code, v.legal_name_vi, v.tax_code, v.si_unit_code, v.tax_authority_code,
                               v.pit_declaration_frequency, v.oa_od_rate, v.oa_od_decision_ref, v.valid_from,
                               v.valid_to
                          from core.legal_entity l
                          join core.legal_entity_version v on v.tenant_id = l.tenant_id and v.legal_entity_id = l.id
                         where l.tenant_id = :t and l.id = :id and v.valid_during @> cast(:d as date)""")
                .param("t", TenantContext.current().tenantId()).param("id", legalEntityId).param("d", date)
                .query((rs, n) -> new Profile(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("legal_name_vi"), rs.getString("tax_code"), rs.getString("si_unit_code"),
                        rs.getString("tax_authority_code"), rs.getString("pit_declaration_frequency"),
                        rs.getBigDecimal("oa_od_rate"), rs.getString("oa_od_decision_ref"),
                        rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class)))
                .optional();
    }
}

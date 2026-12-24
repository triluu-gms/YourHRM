package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.RetiredMasterDataReferences;

/**
 * Core's records on retired master data (BR-CORE-087): locations and legal entities on a retired admin unit (current
 * or future versions), active payer bank accounts at a retired bank or branch.
 */
@Component
class CoreRetiredMasterDataReferences implements RetiredMasterDataReferences {

    private static final List<String> NONE = List.of("~none~");

    private final JdbcClient jdbc;

    CoreRetiredMasterDataReferences(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<Reference> find(Map<String, Set<String>> retired) {
        List<Reference> out = new ArrayList<>();
        Set<String> units = retired.getOrDefault("ADMIN_UNIT", Set.of());
        if (!units.isEmpty()) {
            out.addAll(jdbc.sql("""
                    select distinct on (l.id) l.id, l.code || ' - ' || v.name, v.admin_unit_code
                      from core.location_version v
                      join core.location l on l.tenant_id = v.tenant_id and l.id = v.location_id
                     where v.admin_unit_code in (:c) and (v.valid_to is null or v.valid_to > current_date)
                       and l.status <> 'CLOSED'
                     order by l.id, v.valid_from""")
                    .param("c", List.copyOf(units))
                    .query((rs, n) -> new Reference("core", "core.location", rs.getObject(1, UUID.class),
                            rs.getString(2), "ADMIN_UNIT", rs.getString(3)))
                    .list());
            out.addAll(jdbc.sql("""
                    select distinct on (e.id) e.id, e.code || ' - ' || coalesce(v.short_name, v.legal_name_vi),
                           v.admin_unit_code
                      from core.legal_entity_version v
                      join core.legal_entity e on e.tenant_id = v.tenant_id and e.id = v.legal_entity_id
                     where v.admin_unit_code in (:c) and (v.valid_to is null or v.valid_to > current_date)
                       and e.status <> 'DISSOLVED'
                     order by e.id, v.valid_from""")
                    .param("c", List.copyOf(units))
                    .query((rs, n) -> new Reference("core", "core.legal_entity", rs.getObject(1, UUID.class),
                            rs.getString(2), "ADMIN_UNIT", rs.getString(3)))
                    .list());
        }
        Set<String> banks = retired.getOrDefault("BANK", Set.of());
        Set<String> branches = retired.getOrDefault("BANK_BRANCH", Set.of());
        if (!banks.isEmpty() || !branches.isEmpty()) {
            out.addAll(jdbc.sql("""
                    select a.id, a.account_name || ' (*' || a.account_no_last4 || ', ' || a.purpose || ')',
                           case when a.bank_code in (:b) then 'BANK' else 'BANK_BRANCH' end,
                           case when a.bank_code in (:b) then a.bank_code else a.bank_code || '/' || a.branch_code end
                      from core.legal_entity_bank_account a
                     where a.status = 'ACTIVE'
                       and (a.bank_code in (:b) or a.bank_code || '/' || a.branch_code in (:br))""")
                    .param("b", banks.isEmpty() ? NONE : List.copyOf(banks))
                    .param("br", branches.isEmpty() ? NONE : List.copyOf(branches))
                    .query((rs, n) -> new Reference("core", "core.legal_entity_bank_account",
                            rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)))
                    .list());
        }
        return out;
    }
}

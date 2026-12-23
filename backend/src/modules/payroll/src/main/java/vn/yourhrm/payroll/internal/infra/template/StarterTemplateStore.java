package vn.yourhrm.payroll.internal.infra.template;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code pay.starter_template_application} (BR-PAY-011), inside the caller's transaction. */
@Component
public class StarterTemplateStore {

    private final PayDb db;
    private final JsonMapper json = JsonMapper.builder().build();

    public StarterTemplateStore(PayDb db) {
        this.db = db;
    }

    public UUID insert(String code, String version, UUID legalEntityId, String chart, LocalDate validFrom,
            Map<String, Object> result) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.starter_template_application (tenant_id, id, template_code, template_version,
                               legal_entity_id, chart_of_accounts, valid_from, result, applied_by)
                        values (:t, :id, :c, :v, :le, :coa, :from, cast(:r as jsonb), :by)""")
                .param("t", TenantContext.current().tenantId()).param("id", id).param("c", code).param("v", version)
                .param("le", legalEntityId).param("coa", chart).param("from", validFrom)
                .param("r", json.writeValueAsString(result)).param("by", TenantContext.current().userAccountId())
                .update();
        return id;
    }

    /** The applications, latest first: id, template, version, legal entity, chart, start, result, when, who. */
    public List<Map<String, Object>> applications() {
        return db.jdbc().sql("""
                        select id, template_code, template_version, legal_entity_id, chart_of_accounts, valid_from,
                               result::text as result, applied_at, applied_by
                          from pay.starter_template_application where tenant_id = :t
                         order by applied_at desc, id desc""")
                .param("t", TenantContext.current().tenantId())
                .query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("id", UUID.class));
                    m.put("templateCode", rs.getString("template_code"));
                    m.put("templateVersion", rs.getString("template_version"));
                    m.put("legalEntityId", rs.getObject("legal_entity_id", UUID.class));
                    m.put("chartOfAccounts", rs.getString("chart_of_accounts"));
                    m.put("validFrom", rs.getObject("valid_from", LocalDate.class));
                    m.put("result", json.readValue(rs.getString("result"),
                            new TypeReference<Map<String, Object>>() {
                            }));
                    m.put("appliedAt", rs.getObject("applied_at", java.time.OffsetDateTime.class).toInstant());
                    m.put("appliedBy", rs.getObject("applied_by", UUID.class));
                    return m;
                }).list();
    }
}

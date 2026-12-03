package vn.yourhrm.payroll.internal.infra.bankfile;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.bank_file_template} (US-PAY-099). Reads see the tenant's rows and the platform's global rows
 * (RLS {@code tenant_or_global_read}); writes only the tenant's. Row-audited by the database.
 */
@Component
public class BankFileTemplateStore {

    public record TemplateRow(UUID id, UUID tenantId, String code, String bankCode, String name,
            int templateVersion, String fileFormat, String transferScope, String encoding,
            Map<String, Object> layout, String status, int version) {
    }

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private static final String COLUMNS = """
            select id, tenant_id, code, bank_code, name, template_version, file_format, transfer_scope, encoding,
                   layout::text as layout, status, version
              from pay.bank_file_template
            """;

    private final PayDb db;
    private final JsonMapper json;

    public BankFileTemplateStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public List<TemplateRow> list(String bankCode, String status) {
        return db.jdbc().sql(COLUMNS + """
                         where (cast(:b as text) is null or bank_code = :b)
                           and (cast(:st as text) is null or status = :st)
                         order by code, template_version""")
                .param("b", bankCode).param("st", status).query(this::row).list();
    }

    public Optional<TemplateRow> get(UUID id) {
        return db.jdbc().sql(COLUMNS + " where id = :id").param("id", id).query(this::row).optional();
    }

    /** The highest version of {@code code} the tenant itself holds (0 when none). */
    public int maxTenantVersion(String code) {
        Integer v = db.jdbc().sql("""
                        select max(template_version) from pay.bank_file_template where tenant_id = :t and code = :c
                        """)
                .param("t", tenant()).param("c", code).query(Integer.class).optional().orElse(null);
        return v == null ? 0 : v;
    }

    public UUID insert(String code, String bankCode, String name, int templateVersion, String fileFormat,
            String transferScope, String encoding, Map<String, Object> layout) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.bank_file_template (tenant_id, id, code, bank_code, name, template_version,
                               file_format, transfer_scope, encoding, layout, created_by, updated_by)
                        values (:t, :id, :code, :bank, :name, :v, :fmt, :scope, :enc, cast(:layout as jsonb), :by,
                                :by)
                        """)
                .param("t", tenant()).param("id", id).param("code", code).param("bank", bankCode)
                .param("name", name).param("v", templateVersion).param("fmt", fileFormat)
                .param("scope", transferScope).param("enc", encoding)
                .param("layout", json.writeValueAsString(layout))
                .param("by", TenantContext.current().userAccountId()).update();
        return id;
    }

    /** @return false when stale or not the tenant's own row */
    public boolean setStatus(UUID id, String status, int version) {
        return db.jdbc().sql("""
                        update pay.bank_file_template
                           set status = :st, updated_at = now(), updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v
                        """)
                .param("st", status).param("by", TenantContext.current().userAccountId()).param("t", tenant())
                .param("id", id).param("v", version).update() == 1;
    }

    private TemplateRow row(ResultSet rs, int n) throws SQLException {
        return new TemplateRow(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
                rs.getString("code"), rs.getString("bank_code"), rs.getString("name"), rs.getInt("template_version"),
                rs.getString("file_format"), rs.getString("transfer_scope"), rs.getString("encoding"),
                json.readValue(rs.getString("layout"), MAP), rs.getString("status"), rs.getInt("version"));
    }
}

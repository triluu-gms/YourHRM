package vn.yourhrm.payroll.internal.infra.gl;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.domain.calc.SystemComponentNames;
import vn.yourhrm.payroll.internal.domain.gl.GlMapping;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.gl_mapping} (US-PAY-101) with the code of the mapped {@code pay.salary_component}. Every method
 * runs inside the caller's Payroll transaction; rows are row-audited by the database.
 */
@Component
public class GlMappingStore {

    public record MappingRow(GlMapping mapping, int version) {
    }

    /** A tenant component: code, type, status, engine-owned or not. */
    public record ComponentRef(UUID id, String code, String type, String status, boolean system) {
    }

    private static final TypeReference<Map<String, String>> MAP = new TypeReference<>() {
    };

    private static final String COLUMNS = """
            select m.id, m.legal_entity_id, m.component_id, c.code, m.cost_category, m.chart_of_accounts,
                   m.debit_account, m.credit_account, m.segment_rules::text as segment_rules, m.valid_from,
                   m.valid_to, m.version
              from pay.gl_mapping m
              join pay.salary_component c on c.tenant_id = m.tenant_id and c.id = m.component_id
            """;

    private final PayDb db;
    private final JsonMapper json;

    public GlMappingStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    /**
     * The tenant's mappings: with {@code legalEntityId}, the legal entity's own and the tenant-wide ones; with
     * {@code asOf}, only those in force on that date.
     */
    public List<MappingRow> mappings(UUID legalEntityId, String componentCode, LocalDate asOf) {
        return db.jdbc().sql(COLUMNS + """
                         where m.tenant_id = :t
                           and (cast(:le as uuid) is null or m.legal_entity_id is null or m.legal_entity_id = :le)
                           and (cast(:code as text) is null or c.code = :code)
                           and (cast(:d as date) is null or (m.valid_from <= :d
                                and (m.valid_to is null or m.valid_to > :d)))
                         order by c.code, m.legal_entity_id nulls first, m.cost_category, m.valid_from""")
                .param("t", tenant()).param("le", legalEntityId).param("code", componentCode).param("d", asOf)
                .query(this::row).list();
    }

    public Optional<MappingRow> mapping(UUID id) {
        return db.jdbc().sql(COLUMNS + " where m.tenant_id = :t and m.id = :id")
                .param("t", tenant()).param("id", id).query(this::row).optional();
    }

    public UUID insert(GlMapping m) {
        UUID id = Ids.newId();
        overlapSafe(() -> db.jdbc().sql("""
                        insert into pay.gl_mapping (tenant_id, id, legal_entity_id, component_id, cost_category,
                               chart_of_accounts, debit_account, credit_account, segment_rules, valid_from, valid_to,
                               created_by, updated_by)
                        values (:t, :id, :le, :c, :cat, :coa, :dr, :cr, cast(:seg as jsonb), :from, :to, :by, :by)
                        """)
                .param("t", tenant()).param("id", id).param("le", m.legalEntityId()).param("c", m.componentId())
                .param("cat", m.costCategory()).param("coa", m.chartOfAccounts()).param("dr", m.debitAccount())
                .param("cr", m.creditAccount()).param("seg", segments(m)).param("from", m.validFrom())
                .param("to", m.validTo()).param("by", actor()).update());
        return id;
    }

    /** Changes everything but the component and the legal entity. @return false when stale */
    public boolean update(UUID id, GlMapping m, int version) {
        return overlapSafe(() -> db.jdbc().sql("""
                        update pay.gl_mapping
                           set cost_category = :cat, chart_of_accounts = :coa, debit_account = :dr,
                               credit_account = :cr, segment_rules = cast(:seg as jsonb), valid_from = :from,
                               valid_to = :to, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v
                        """)
                .param("cat", m.costCategory()).param("coa", m.chartOfAccounts()).param("dr", m.debitAccount())
                .param("cr", m.creditAccount()).param("seg", segments(m)).param("from", m.validFrom())
                .param("to", m.validTo()).param("by", actor()).param("t", tenant()).param("id", id)
                .param("v", version).update()) == 1;
    }

    // ============================================================================================ components

    public Optional<ComponentRef> component(String code) {
        return db.jdbc().sql("""
                        select id, code, component_type, status, is_system
                          from pay.salary_component where tenant_id = :t and code = :code
                        """)
                .param("t", tenant()).param("code", code).query(GlMappingStore::ref).optional();
    }

    /** Vietnamese name of every component of the tenant, by code (the description of GL journal lines). */
    public Map<String, String> componentNames() {
        Map<String, String> out = new java.util.HashMap<>();
        db.jdbc().sql("select code, name from pay.salary_component where tenant_id = :t")
                .param("t", tenant()).query((rs, n) -> out.put(rs.getString(1), rs.getString(2))).list();
        return out;
    }

    /** The tenant's active components, by code. */
    public List<ComponentRef> activeComponents() {
        return db.jdbc().sql("""
                        select id, code, component_type, status, is_system
                          from pay.salary_component where tenant_id = :t and status = 'ACTIVE' order by code
                        """)
                .param("t", tenant()).query(GlMappingStore::ref).list();
    }

    /**
     * An engine-owned component of a kernel code (SI_EE, PIT, NET_PAY ...), so that it can be mapped; named after
     * {@link SystemComponentNames} (FE-BUG-019).
     */
    public UUID insertSystemComponent(String code, String type) {
        UUID id = Ids.newId();
        SystemComponentNames.Name name = SystemComponentNames.of(code);
        db.jdbc().sql("""
                        insert into pay.salary_component (tenant_id, id, code, name, name_en, component_type,
                               is_system, created_by, updated_by)
                        values (:t, :id, :code, :name, :nameEn, :type, true, :by, :by)
                        on conflict (tenant_id, code) do nothing
                        """)
                .param("t", tenant()).param("id", id).param("code", code).param("name", name.vi())
                .param("nameEn", name.en()).param("type", type).param("by", actor()).update();
        return component(code).orElseThrow().id();
    }

    private static ComponentRef ref(ResultSet rs, int n) throws SQLException {
        return new ComponentRef(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("component_type"),
                rs.getString("status"), rs.getBoolean("is_system"));
    }

    private int overlapSafe(java.util.function.IntSupplier write) {
        try {
            return write.getAsInt();
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMessage()).contains("gl_mapping_period_ex")) {
                throw ApiException.conflict("gl-mapping-overlap", "Another mapping of this component, legal entity"
                        + " and cost category is in force in the same period");
            }
            throw e;
        }
    }

    private String segments(GlMapping m) {
        return m.segmentRules().isEmpty() ? null : json.writeValueAsString(m.segmentRules());
    }

    private MappingRow row(ResultSet rs, int n) throws SQLException {
        String seg = rs.getString("segment_rules");
        return new MappingRow(new GlMapping(rs.getObject("id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("component_id", UUID.class),
                rs.getString("code"), rs.getString("cost_category"), rs.getString("chart_of_accounts"),
                rs.getString("debit_account"), rs.getString("credit_account"),
                seg == null ? Map.of() : json.readValue(seg, MAP), rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class)), rs.getInt("version"));
    }
}

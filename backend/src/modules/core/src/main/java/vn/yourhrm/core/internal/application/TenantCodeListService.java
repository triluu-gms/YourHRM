package vn.yourhrm.core.internal.application;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Tenant code lists (BR-CORE-083): lists the tenant defines itself ({@code core.tenant_code_list}, code {@code T_*}),
 * and tenant values on top of vendor lists, all stored as tenant rows of {@code core.code_value} so every module reads
 * them through {@code core.v_code_value_effective} (a tenant row shadows the vendor row of the same code).
 * <ul>
 *   <li>tenant list: any value (code, VI/EN label, order, active flag, validity);</li>
 *   <li>vendor list flagged {@code is_tenant_extensible}: new tenant codes may be added;</li>
 *   <li>any vendor list (statutory ones included): a vendor value may be deactivated for the tenant (a shadow row with
 *       {@code is_active = false}) and restored; a statutory list never takes new codes.</li>
 * </ul>
 */
@Service
public class TenantCodeListService {

    private final JdbcClient jdbc;
    private final CoreJson json;

    public TenantCodeListService(JdbcClient jdbc, CoreJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record ListView(String listCode, String nameVi, String nameEn, String description, String origin,
            boolean tenantExtensible, boolean statutory, boolean active, Integer version) {
    }

    public record ListCommand(String listCode, String nameVi, String nameEn, String description, Boolean active) {
    }

    /** {@code origin}: VENDOR (global row), TENANT (tenant-only code) or OVERRIDE (tenant row shadowing a vendor code). */
    public record ValueView(UUID id, String valueCode, String labelVi, String labelEn, int sortOrder,
            Map<String, Object> attributes, boolean active, LocalDate validFrom, LocalDate validTo, String origin,
            int version) {
    }

    public record ValueCommand(String valueCode, String labelVi, String labelEn, Integer sortOrder,
            Map<String, Object> attributes, Boolean active, LocalDate validFrom, LocalDate validTo) {
    }

    private record ListInfo(String code, boolean tenantList, boolean extensible, boolean statutory) {
    }

    // ------------------------------------------------------------------------------------ lists

    @Transactional(readOnly = true)
    public List<ListView> lists() {
        return jdbc.sql("""
                        select list_code, name_vi, name_en, null, 'VENDOR', is_tenant_extensible, is_statutory, true,
                               null::int
                          from core.code_list
                        union all
                        select list_code, name_vi, name_en, description, 'TENANT', true, false, is_active, version
                          from core.tenant_code_list where tenant_id = :t
                         order by 1""")
                .param("t", tenant())
                .query((rs, n) -> new ListView(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBoolean(6), rs.getBoolean(7), rs.getBoolean(8),
                        (Integer) rs.getObject(9)))
                .list();
    }

    @Transactional
    public ListView createList(ListCommand c) {
        if (c.listCode() == null || !c.listCode().matches("^T_[A-Z0-9_]{1,60}$")) {
            throw ApiException.unprocessable("invalid-list-code",
                    "A tenant list code starts with T_ followed by upper case letters, digits or _");
        }
        requireNames(c.nameVi(), c.nameEn());
        try {
            jdbc.sql("""
                            insert into core.tenant_code_list (tenant_id, list_code, name_vi, name_en, description,
                                   is_active, created_by, updated_by)
                            values (:t, :c, :vi, :en, :d, coalesce(:a, true), :u, :u)""")
                    .param("t", tenant()).param("c", c.listCode()).param("vi", c.nameVi()).param("en", c.nameEn())
                    .param("d", c.description()).param("a", c.active()).param("u", user()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "List " + c.listCode() + " exists");
        }
        return list(c.listCode());
    }

    @Transactional
    public ListView updateList(String listCode, ListCommand c) {
        ListInfo info = info(listCode);
        if (!info.tenantList()) {
            throw ApiException.conflict("vendor-list", "A vendor list cannot be renamed; add or deactivate values");
        }
        ListView current = list(listCode);
        jdbc.sql("""
                        update core.tenant_code_list set name_vi = :vi, name_en = :en, description = :d,
                               is_active = :a, updated_by = :u, version = version + 1
                         where tenant_id = :t and list_code = :c""")
                .param("vi", c.nameVi() == null ? current.nameVi() : c.nameVi())
                .param("en", c.nameEn() == null ? current.nameEn() : c.nameEn())
                .param("d", c.description() == null ? current.description() : c.description())
                .param("a", c.active() == null ? current.active() : c.active()).param("u", user())
                .param("t", tenant()).param("c", listCode).update();
        return list(listCode);
    }

    // ------------------------------------------------------------------------------------ values

    /** Every value of the list visible to the tenant (vendor, tenant and override rows), all dates. */
    @Transactional(readOnly = true)
    public List<ValueView> values(String listCode) {
        info(listCode);
        return jdbc.sql("""
                        select e.id, e.value_code, e.label_vi, e.label_en, e.sort_order, e.attributes::text, e.is_active,
                               e.valid_from, e.valid_to,
                               case when e.tenant_id = sys.global_tenant_id() then 'VENDOR'
                                    when exists (select 1 from core.code_value g where g.tenant_id = sys.global_tenant_id()
                                                    and g.list_code = e.list_code and g.value_code = e.value_code)
                                    then 'OVERRIDE' else 'TENANT' end,
                               e.version
                          from core.v_code_value_effective e
                         where e.list_code = :l
                         order by e.sort_order, e.label_vi""")
                .param("l", listCode).query(this::mapValue).list();
    }

    @Transactional
    public ValueView addValue(String listCode, ValueCommand c) {
        ListInfo info = info(listCode);
        if (c.valueCode() == null || !c.valueCode().matches("^[A-Za-z0-9_.\\-]{1,60}$")) {
            throw ApiException.unprocessable("invalid-value-code", "A value code has 1-60 letters, digits, _ . -");
        }
        requireNames(c.labelVi(), c.labelEn());
        boolean vendorCode = vendorValue(listCode, c.valueCode()).isPresent();
        if (vendorCode) {
            throw ApiException.conflict("vendor-value",
                    "Code " + c.valueCode() + " is a vendor value: deactivate or restore it instead");
        }
        if (!info.tenantList()) {
            if (info.statutory()) {
                throw ApiException.unprocessable("statutory-list",
                        "List " + listCode + " is statutory: values may only be deactivated");
            }
            if (!info.extensible()) {
                throw ApiException.unprocessable("list-not-extensible",
                        "List " + listCode + " does not take tenant values");
            }
        }
        checkPeriod(c.validFrom(), c.validTo());
        UUID id = Ids.newId();
        try {
            jdbc.sql("""
                            insert into core.code_value (tenant_id, id, list_code, value_code, label_vi, label_en,
                                   sort_order, attributes, is_active, valid_from, valid_to, created_by, updated_by)
                            values (:t, :id, :l, :v, :vi, :en, coalesce(:s, 0), cast(:attr as jsonb), coalesce(:a, true),
                                    coalesce(:from, date '1900-01-01'), :to, :u, :u)""")
                    .param("t", tenant()).param("id", id).param("l", listCode).param("v", c.valueCode())
                    .param("vi", c.labelVi()).param("en", c.labelEn()).param("s", c.sortOrder())
                    .param("attr", json.write(c.attributes() == null ? Map.of() : c.attributes()))
                    .param("a", c.active()).param("from", c.validFrom()).param("to", c.validTo()).param("u", user())
                    .update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "Value " + c.valueCode() + " exists in " + listCode);
        }
        return value(listCode, c.valueCode());
    }

    /** Updates a tenant value (labels, order, active, validity, attributes). Vendor values: use deactivate/restore. */
    @Transactional
    public ValueView updateValue(String listCode, String valueCode, ValueCommand c, Integer expectedVersion) {
        info(listCode);
        ValueView current = value(listCode, valueCode);
        if ("VENDOR".equals(current.origin())) {
            throw ApiException.conflict("vendor-value", "A vendor value is changed by deactivating or restoring it");
        }
        if ("OVERRIDE".equals(current.origin()) && (c.labelVi() != null || c.labelEn() != null)) {
            throw ApiException.unprocessable("override-labels",
                    "A deactivated vendor value keeps the vendor labels; restore it instead");
        }
        if (expectedVersion != null && expectedVersion != current.version()) {
            throw ApiException.conflict("stale-version", "The value was changed by someone else");
        }
        LocalDate from = c.validFrom() == null ? current.validFrom() : c.validFrom();
        LocalDate to = c.validTo() == null ? current.validTo() : c.validTo();
        checkPeriod(from, to);
        jdbc.sql("""
                        update core.code_value set label_vi = :vi, label_en = :en, sort_order = :s,
                               attributes = cast(:attr as jsonb), is_active = :a, valid_from = :from, valid_to = :to,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("vi", c.labelVi() == null ? current.labelVi() : c.labelVi())
                .param("en", c.labelEn() == null ? current.labelEn() : c.labelEn())
                .param("s", c.sortOrder() == null ? current.sortOrder() : c.sortOrder())
                .param("attr", json.write(c.attributes() == null ? current.attributes() : c.attributes()))
                .param("a", c.active() == null ? current.active() : c.active()).param("from", from).param("to", to)
                .param("u", user()).param("t", tenant()).param("id", current.id()).update();
        return value(listCode, valueCode);
    }

    /** Hides a vendor value for the tenant (shadow row, inactive). */
    @Transactional
    public ValueView deactivateVendorValue(String listCode, String valueCode) {
        info(listCode);
        ValueView vendor = vendorValue(listCode, valueCode)
                .orElseThrow(() -> ApiException.notFound("Vendor value", listCode + "/" + valueCode));
        jdbc.sql("""
                        insert into core.code_value (tenant_id, id, list_code, value_code, label_vi, label_en,
                               sort_order, attributes, is_active, valid_from, valid_to, created_by, updated_by)
                        values (:t, :id, :l, :v, :vi, :en, :s, cast(:attr as jsonb), false, :from, :to, :u, :u)
                        on conflict (tenant_id, list_code, value_code) do update
                           set is_active = false, updated_by = excluded.updated_by,
                               version = core.code_value.version + 1""")
                .param("t", tenant()).param("id", Ids.newId()).param("l", listCode).param("v", valueCode)
                .param("vi", vendor.labelVi()).param("en", vendor.labelEn()).param("s", vendor.sortOrder())
                .param("attr", json.write(vendor.attributes())).param("from", vendor.validFrom())
                .param("to", vendor.validTo()).param("u", user()).update();
        return value(listCode, valueCode);
    }

    /** Removes the tenant's shadow of a vendor value: the vendor value applies again. */
    @Transactional
    public ValueView restoreVendorValue(String listCode, String valueCode) {
        info(listCode);
        if (vendorValue(listCode, valueCode).isEmpty()) {
            throw ApiException.notFound("Vendor value", listCode + "/" + valueCode);
        }
        jdbc.sql("delete from core.code_value where tenant_id = :t and list_code = :l and value_code = :v")
                .param("t", tenant()).param("l", listCode).param("v", valueCode).update();
        return value(listCode, valueCode);
    }

    // ------------------------------------------------------------------------------------ helpers

    private ListView list(String listCode) {
        return lists().stream().filter(l -> l.listCode().equals(listCode)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Code list", listCode));
    }

    private ValueView value(String listCode, String valueCode) {
        return values(listCode).stream().filter(v -> v.valueCode().equals(valueCode)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Code value", listCode + "/" + valueCode));
    }

    private Optional<ValueView> vendorValue(String listCode, String valueCode) {
        return jdbc.sql("""
                        select id, value_code, label_vi, label_en, sort_order, attributes::text, is_active, valid_from,
                               valid_to, 'VENDOR', version
                          from core.code_value
                         where tenant_id = sys.global_tenant_id() and list_code = :l and value_code = :v""")
                .param("l", listCode).param("v", valueCode).query(this::mapValue).optional();
    }

    private ListInfo info(String listCode) {
        return jdbc.sql("""
                        select list_code, false, is_tenant_extensible, is_statutory from core.code_list where list_code = :l
                        union all
                        select list_code, true, true, false from core.tenant_code_list where tenant_id = :t and list_code = :l""")
                .param("l", listCode).param("t", tenant())
                .query((rs, n) -> new ListInfo(rs.getString(1), rs.getBoolean(2), rs.getBoolean(3), rs.getBoolean(4)))
                .optional().orElseThrow(() -> ApiException.notFound("Code list", listCode));
    }

    private ValueView mapValue(ResultSet rs, int n) throws SQLException {
        return new ValueView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getInt(5), json.map(rs.getString(6)), rs.getBoolean(7), rs.getObject(8, LocalDate.class),
                rs.getObject(9, LocalDate.class), rs.getString(10), rs.getInt(11));
    }

    private static void requireNames(String vi, String en) {
        if (vi == null || vi.isBlank() || en == null || en.isBlank()) {
            throw ApiException.unprocessable("labels-required", "Vietnamese and English labels are required");
        }
    }

    private static void checkPeriod(LocalDate from, LocalDate to) {
        if (from != null && to != null && !to.isAfter(from)) {
            throw ApiException.unprocessable("invalid-period", "validTo must be after validFrom (end is exclusive)");
        }
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}

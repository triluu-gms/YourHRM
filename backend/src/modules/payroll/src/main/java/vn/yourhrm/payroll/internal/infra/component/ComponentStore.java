package vn.yourhrm.payroll.internal.infra.component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.CalcSettings;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.GrossNetScope;
import vn.yourhrm.payroll.internal.domain.component.NonProratedRule;
import vn.yourhrm.payroll.internal.domain.component.PayslipSettings;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.component.ProrationBasis;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Bases;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.GrossNet;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Pit;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Proration;
import vn.yourhrm.payroll.internal.domain.component.VersionRules;
import vn.yourhrm.payroll.internal.domain.component.VersionSpec;
import vn.yourhrm.payroll.internal.domain.component.VersionStatus;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.Dated;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.salary_component} and {@code pay.component_version}. Every method runs inside the caller's Payroll
 * transaction. Only the tenant's own rows are read: the platform templates of the sentinel tenant (visible through the
 * tenant-or-global RLS policy) are BR-PAY-011, Phase 2. Every write is row-audited by the database
 * ({@code audit.attach_row_audit}, BR-PAY-121).
 *
 * <p>The version columns are mapped in exactly three places: {@link #VERSION_COLUMNS} / {@link #version(ResultSet)}
 * (read) and {@link #specParams(VersionSpec)} with the INSERT / UPDATE column lists (write), the BR-PAY-002 flag
 * columns included.
 */
@Component
public class ComponentStore {

    /** The header of a component (insert / update); {@code code} never changes after insert. */
    public record ComponentData(String code, String nameVi, String nameEn, ComponentType type,
            boolean contractAllowance) {
    }

    public record ComponentRow(UUID id, ComponentData data, boolean system, String status, int version) {
    }

    public record VersionRow(UUID id, UUID componentId, VersionSpec spec, VersionStatus status, int version) {

        public Dated dated() {
            return new Dated(id, spec.period());
        }
    }

    private final PayDb db;

    public ComponentStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ components

    private static final String COMPONENT_COLUMNS = """
            select id, code, name, name_en, component_type, is_contract_allowance, is_system, status, version
              from pay.salary_component""";

    /** The tenant's components, optionally filtered by type and / or status, ordered by code. */
    public List<ComponentRow> components(ComponentType type, String status) {
        return db.jdbc().sql(COMPONENT_COLUMNS + " " + """
                         where tenant_id = :t
                           and (cast(:type as text) is null or component_type = :type)
                           and (cast(:status as text) is null or status = :status)
                         order by code""")
                .param("t", tenant()).param("type", type == null ? null : type.name()).param("status", status)
                .query(ComponentStore::component).list();
    }

    public Optional<ComponentRow> component(UUID id) {
        return db.jdbc().sql(COMPONENT_COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(ComponentStore::component).optional();
    }

    /** The component, row-locked until the end of the transaction (serialises version activations). */
    public Optional<ComponentRow> lockComponent(UUID id) {
        return db.jdbc().sql(COMPONENT_COLUMNS + " where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(ComponentStore::component).optional();
    }

    public UUID insertComponent(ComponentData d) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into pay.salary_component (tenant_id, id, code, name, name_en, component_type,
                                   is_contract_allowance, created_by, updated_by)
                            values (:t, :id, :code, :vi, :en, :type, :ca, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("code", d.code()).param("vi", d.nameVi())
                    .param("en", d.nameEn()).param("type", d.type().name()).param("ca", d.contractAllowance())
                    .param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            throw StoreErrors.translate(e, "salary_component_code_uq", "component-code-taken",
                    "A pay component with code " + d.code() + " already exists");
        }
        return id;
    }

    public Optional<ComponentRow> componentByCode(String code) {
        return db.jdbc().sql(COMPONENT_COLUMNS + " where tenant_id = :t and code = :code")
                .param("t", tenant()).param("code", code).query(ComponentStore::component).optional();
    }

    /** Inserts an engine-owned ({@code is_system}) component unless the code exists (decision PAY-P2-27). */
    public void insertSystemComponent(ComponentData d) {
        db.jdbc().sql("""
                        insert into pay.salary_component (tenant_id, code, name, name_en, component_type,
                               is_contract_allowance, is_system, created_by, updated_by)
                        values (:t, :code, :vi, :en, :type, :ca, true, :by, :by)
                        on conflict (tenant_id, code) do nothing""")
                .param("t", tenant()).param("code", d.code()).param("vi", d.nameVi()).param("en", d.nameEn())
                .param("type", d.type().name()).param("ca", d.contractAllowance()).param("by", actor()).update();
    }

    /** Makes a tenant-created component engine-owned and ACTIVE (taken over by a system code, PAY-P2-27). */
    public void markSystem(UUID id) {
        db.jdbc().sql("""
                        update pay.salary_component
                           set is_system = true, status = 'ACTIVE', updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and not is_system""")
                .param("by", actor()).param("t", tenant()).param("id", id).update();
    }

    /** Changes names, type, contract-allowance flag and status (never the code). @return false when stale */
    public boolean updateComponent(UUID id, ComponentData d, String status, int version) {
        return db.jdbc().sql("""
                        update pay.salary_component
                           set name = :vi, name_en = :en, component_type = :type, is_contract_allowance = :ca,
                               status = :status, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("vi", d.nameVi()).param("en", d.nameEn()).param("type", d.type().name())
                .param("ca", d.contractAllowance()).param("status", status).param("by", actor())
                .param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    private static ComponentRow component(ResultSet rs, int n) throws SQLException {
        return new ComponentRow(rs.getObject("id", UUID.class),
                new ComponentData(rs.getString("code"), rs.getString("name"), rs.getString("name_en"),
                        ComponentType.valueOf(rs.getString("component_type")), rs.getBoolean("is_contract_allowance")),
                rs.getBoolean("is_system"), rs.getString("status"), rs.getInt("version"));
    }

    // ============================================================================================ versions

    private static final String VERSION_COLUMNS = """
            select id, component_id, valid_from, valid_to, calc_method, formula_id, default_amount, currency_code,
                   rounding_mode, rounding_unit, payslip_group, display_order, show_on_payslip,
                   pit_treatment, pit_cap_param_key, pit_cap_amount, pit_cap_period, is_si_basis, is_tu_basis,
                   is_prorated, proration_basis, non_prorated_rule, non_prorated_threshold_days, gross_net_scope,
                   is_net_guaranteed, is_13th_month_basis, is_leave_pay_basis, is_severance_basis, is_ot_rate_basis,
                   status, version
              from pay.component_version""";

    /** Every version of the component (any status), by start date. */
    public List<VersionRow> versions(UUID componentId) {
        return db.jdbc().sql(VERSION_COLUMNS + " " + """
                         where tenant_id = :t and component_id = :c
                         order by valid_from, created_at""")
                .param("t", tenant()).param("c", componentId).query(ComponentStore::version).list();
    }

    public Optional<VersionRow> version(UUID componentId, UUID versionId) {
        return db.jdbc().sql(VERSION_COLUMNS + " where tenant_id = :t and component_id = :c and id = :id")
                .param("t", tenant()).param("c", componentId).param("id", versionId)
                .query(ComponentStore::version).optional();
    }

    /** The ACTIVE versions of the component, by start date. */
    public List<VersionRow> activeVersions(UUID componentId) {
        return db.jdbc().sql(VERSION_COLUMNS + " " + """
                         where tenant_id = :t and component_id = :c and status = 'ACTIVE'
                         order by valid_from""")
                .param("t", tenant()).param("c", componentId).query(ComponentStore::version).list();
    }

    /** The ACTIVE versions of every component of the tenant that overlap {@code period}. */
    public List<VersionRow> activeVersionsOverlapping(EffectivePeriod period) {
        return db.jdbc().sql(VERSION_COLUMNS + " " + """
                         where tenant_id = :t and status = 'ACTIVE'
                           and valid_during && daterange(cast(:from as date), cast(:to as date), '[)')
                         order by component_id, valid_from""")
                .param("t", tenant()).param("from", period.validFrom()).param("to", period.validTo())
                .query(ComponentStore::version).list();
    }

    /** Who created and last changed a version, and when (the row audit holds the full trail, BR-PAY-121). */
    public record VersionStamps(Instant createdAt, UUID createdBy, Instant updatedAt, UUID updatedBy) {
    }

    /** The stamps of every version of the component, by version id. */
    public Map<UUID, VersionStamps> versionStamps(UUID componentId) {
        Map<UUID, VersionStamps> stamps = new HashMap<>();
        db.jdbc().sql("""
                        select id, created_at, created_by, updated_at, updated_by from pay.component_version
                         where tenant_id = :t and component_id = :c""")
                .param("t", tenant()).param("c", componentId)
                .query((rs, n) -> stamps.put(rs.getObject("id", UUID.class), new VersionStamps(
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("created_by", UUID.class),
                        rs.getObject("updated_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("updated_by", UUID.class))))
                .list();
        return stamps;
    }

    /** Inserts a DRAFT version. */
    public UUID insertVersion(UUID componentId, VersionSpec spec) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.component_version (tenant_id, id, component_id, valid_from, valid_to,
                               calc_method, formula_id, default_amount, currency_code, rounding_mode, rounding_unit,
                               payslip_group, display_order, show_on_payslip,
                               pit_treatment, pit_cap_param_key, pit_cap_amount, pit_cap_period, is_si_basis,
                               is_tu_basis, is_prorated, proration_basis, non_prorated_rule,
                               non_prorated_threshold_days, gross_net_scope, is_net_guaranteed, is_13th_month_basis,
                               is_leave_pay_basis, is_severance_basis, is_ot_rate_basis,
                               status, created_by, updated_by)
                        values (:t, :id, :c, :vf, :vt, :method, :formula, :amount, :currency, :rmode, :runit,
                                :pgroup, :porder, :pshow,
                                :pit, :pitkey, :pitamount, :pitperiod, :si, :tu, :prorated, :pbasis, :nprule,
                                :npdays, :gn, :netg, :m13, :leave, :sev, :ot,
                                'DRAFT', :by, :by)""")
                .params(specParams(spec)).param("t", tenant()).param("id", id).param("c", componentId)
                .param("by", actor()).update();
        return id;
    }

    /** Replaces the content of a DRAFT version. @return false when stale or no longer a draft */
    public boolean updateDraftVersion(UUID versionId, VersionSpec spec, int version) {
        return db.jdbc().sql("""
                        update pay.component_version
                           set valid_from = :vf, valid_to = :vt, calc_method = :method, formula_id = :formula,
                               default_amount = :amount, currency_code = :currency, rounding_mode = :rmode,
                               rounding_unit = :runit, payslip_group = :pgroup, display_order = :porder,
                               show_on_payslip = :pshow,
                               pit_treatment = :pit, pit_cap_param_key = :pitkey, pit_cap_amount = :pitamount,
                               pit_cap_period = :pitperiod, is_si_basis = :si, is_tu_basis = :tu,
                               is_prorated = :prorated, proration_basis = :pbasis, non_prorated_rule = :nprule,
                               non_prorated_threshold_days = :npdays, gross_net_scope = :gn,
                               is_net_guaranteed = :netg, is_13th_month_basis = :m13, is_leave_pay_basis = :leave,
                               is_severance_basis = :sev, is_ot_rate_basis = :ot,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v and status = 'DRAFT'""")
                .params(specParams(spec)).param("by", actor()).param("t", tenant()).param("id", versionId)
                .param("v", version).update() == 1;
    }

    /** Deletes a DRAFT version. @return false when stale or no longer a draft */
    public boolean deleteDraftVersion(UUID versionId, int version) {
        return db.jdbc().sql("""
                        delete from pay.component_version
                         where tenant_id = :t and id = :id and version = :v and status = 'DRAFT'""")
                .param("t", tenant()).param("id", versionId).param("v", version).update() == 1;
    }

    /**
     * Moves a version to {@code to} if it is in status {@code from} with the given row version. A concurrent overlap
     * that slipped past the caller's check surfaces as the 409 {@code component-version-overlap}.
     *
     * @return false when stale or not in status {@code from}
     */
    public boolean changeVersionStatus(UUID versionId, VersionStatus from, VersionStatus to, int version) {
        try {
            return db.jdbc().sql("""
                            update pay.component_version
                               set status = :to, updated_by = :by, version = version + 1
                             where tenant_id = :t and id = :id and version = :v and status = :from""")
                    .param("to", to.name()).param("from", from.name()).param("by", actor()).param("t", tenant())
                    .param("id", versionId).param("v", version).update() == 1;
        } catch (DataIntegrityViolationException e) {
            throw StoreErrors.translate(e, "component_version_period_ex", "component-version-overlap",
                    "Another ACTIVE version of this component overlaps these dates");
        }
    }

    /** Ends an ACTIVE version (exclusive end date), when a newer version takes over. */
    public void endVersion(UUID versionId, LocalDate validTo) {
        db.jdbc().sql("""
                        update pay.component_version
                           set valid_to = :vt, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("vt", validTo).param("by", actor()).param("t", tenant()).param("id", versionId).update();
    }

    /** Whether the tenant has the formula and it is ACTIVE (the YFL engine itself is US-PAY-001..006). */
    public boolean formulaUsable(UUID formulaId) {
        return db.jdbc().sql("""
                        select count(*) from pay.formula where tenant_id = :t and id = :id and status = 'ACTIVE'""")
                .param("t", tenant()).param("id", formulaId).query(Integer.class).single() > 0;
    }

    private static Map<String, Object> specParams(VersionSpec s) {
        CalcSettings c = s.calc();
        PayslipSettings p = s.payslip();
        Map<String, Object> m = new HashMap<>();
        m.put("vf", s.period().validFrom());
        m.put("vt", s.period().validTo());
        m.put("method", c.method().name());
        m.put("formula", c.formulaId());
        m.put("amount", c.defaultAmount());
        m.put("currency", c.currencyCode());
        m.put("rmode", c.rounding().mode());
        m.put("runit", c.rounding().unit());
        m.put("pgroup", p.group());
        m.put("porder", p.displayOrder());
        m.put("pshow", p.show());
        TreatmentFlags f = s.flags();
        m.put("pit", f.pit().treatment().name());
        m.put("pitkey", f.pit().capParamKey());
        m.put("pitamount", f.pit().capAmount());
        m.put("pitperiod", name(f.pit().capPeriod()));
        m.put("si", f.bases().si());
        m.put("tu", f.bases().tradeUnion());
        m.put("prorated", f.proration().prorated());
        m.put("pbasis", name(f.proration().basis()));
        m.put("nprule", name(f.proration().nonProratedRule()));
        m.put("npdays", f.proration().thresholdDays());
        m.put("gn", f.grossNet().scope().name());
        m.put("netg", f.grossNet().netGuaranteed());
        m.put("m13", f.bases().thirteenthMonth());
        m.put("leave", f.bases().leavePay());
        m.put("sev", f.bases().severance());
        m.put("ot", f.bases().otRate());
        return m;
    }

    private static String name(Enum<?> e) {
        return e == null ? null : e.name();
    }

    private static VersionRow version(ResultSet rs, int n) throws SQLException {
        var amount = rs.getBigDecimal("default_amount");
        CalcSettings calc = new CalcSettings(CalcMethod.valueOf(rs.getString("calc_method")),
                rs.getObject("formula_id", UUID.class), amount == null ? null : VersionRules.money(amount),
                rs.getString("currency_code").strip(),
                new RoundingRule(rs.getString("rounding_mode"), rs.getBigDecimal("rounding_unit")));
        PayslipSettings payslip = new PayslipSettings(rs.getString("payslip_group"), rs.getInt("display_order"),
                rs.getBoolean("show_on_payslip"));
        EffectivePeriod period = new EffectivePeriod(rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class));
        return new VersionRow(rs.getObject("id", UUID.class), rs.getObject("component_id", UUID.class),
                new VersionSpec(period, calc, payslip, flags(rs)), VersionStatus.valueOf(rs.getString("status")),
                rs.getInt("version"));
    }

    /** The BR-PAY-002 flags of a row, as stored (the DDL CHECK constraints guarantee their consistency). */
    private static TreatmentFlags flags(ResultSet rs) throws SQLException {
        var capAmount = rs.getBigDecimal("pit_cap_amount");
        var capPeriod = rs.getString("pit_cap_period");
        var basis = rs.getString("proration_basis");
        var rule = rs.getString("non_prorated_rule");
        var days = rs.getBigDecimal("non_prorated_threshold_days");
        return new TreatmentFlags(
                new Pit(PitTreatment.valueOf(rs.getString("pit_treatment")), rs.getString("pit_cap_param_key"),
                        capAmount == null ? null : VersionRules.money(capAmount),
                        capPeriod == null ? null : PitCapPeriod.valueOf(capPeriod)),
                new Bases(rs.getBoolean("is_si_basis"), rs.getBoolean("is_tu_basis"),
                        rs.getBoolean("is_13th_month_basis"), rs.getBoolean("is_leave_pay_basis"),
                        rs.getBoolean("is_severance_basis"), rs.getBoolean("is_ot_rate_basis")),
                new Proration(rs.getBoolean("is_prorated"), basis == null ? null : ProrationBasis.valueOf(basis),
                        rule == null ? null : NonProratedRule.valueOf(rule),
                        days == null ? null : VersionRules.money(days)),
                new GrossNet(GrossNetScope.valueOf(rs.getString("gross_net_scope")),
                        rs.getBoolean("is_net_guaranteed")));
    }

    /** Maps a violated constraint to a 409; any other integrity error is rethrown unchanged. */
    static final class StoreErrors {

        private StoreErrors() {
        }

        static ApiException translate(DataIntegrityViolationException e, String constraint, String code,
                String message) {
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(constraint)) {
                return ApiException.conflict(code, message);
            }
            throw e;
        }
    }
}

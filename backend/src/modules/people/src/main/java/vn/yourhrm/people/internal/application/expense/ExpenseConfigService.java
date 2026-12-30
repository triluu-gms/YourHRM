package vn.yourhrm.people.internal.application.expense;

import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.actor;
import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.tenant;
import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.trim;
import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.upper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.CompensationCatalogue;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules.Limit;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Expense types and policy limits (BR-PPL-110) and the reimbursement route per type (BR-PPL-112, Q5): PAYROLL (a pay
 * component, taxable or not per the type's PIT flag) or FINANCE_EXPORT (finance export file, Phase-1 file only).
 */
@Service
public class ExpenseConfigService {

    static final List<String> CATEGORIES = List.of("TRAVEL", "ACCOMMODATION", "PER_DIEM", "MEAL", "TRANSPORT",
            "TRAINING", "OTHER");

    public record TypeInput(String code, String name, String category, Boolean receiptRequired,
            Boolean vatInvoiceRequired, Boolean taxable, String reimbursementRoute, String payComponentCode,
            String glAccountCode, Boolean businessTripRequired, Boolean active, Integer version) {
    }

    public record TypeView(UUID id, String code, String name, String category, boolean receiptRequired,
            boolean vatInvoiceRequired, boolean taxable, String reimbursementRoute, String payComponentCode,
            String glAccountCode, boolean businessTripRequired, boolean active, int version) {
    }

    public record LimitInput(UUID expenseTypeId, UUID legalEntityId, UUID gradeId, String tripScope, String basis,
            BigDecimal limitAmount, String currencyCode, String enforcement, LocalDate validFrom, LocalDate validTo,
            Integer version) {
    }

    public record LimitView(UUID id, UUID expenseTypeId, String expenseTypeCode, UUID legalEntityId, UUID gradeId,
            String tripScope, String basis, BigDecimal limitAmount, String currencyCode, String enforcement,
            LocalDate validFrom, LocalDate validTo, int version) {
    }

    private final HrDb db;
    private final CompensationCatalogue catalogue;
    private final BusinessClock clock;

    public ExpenseConfigService(HrDb db, ObjectProvider<CompensationCatalogue> catalogue, BusinessClock clock) {
        this.db = db;
        this.catalogue = catalogue.getIfAvailable(() -> CompensationCatalogue.NONE);
        this.clock = clock;
    }

    // ================================================================================================ types

    @HrTransactional(readOnly = true)
    public List<TypeView> types(Boolean activeOnly) {
        return db.jdbc().sql("""
                        select * from hr.expense_type where tenant_id = :t
                           and (cast(:a as boolean) is null or not cast(:a as boolean) or is_active) order by code""")
                .param("t", tenant()).param("a", activeOnly).query((rs, n) -> type(rs)).list();
    }

    @HrTransactional(readOnly = true)
    public TypeView type(UUID id) {
        return db.jdbc().sql("select * from hr.expense_type where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> type(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Expense type", id));
    }

    @HrTransactional
    public TypeView createType(TypeInput in) {
        TypeInput v = validated(in, null);
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.expense_type (tenant_id, id, code, name, category, receipt_required,
                                   vat_invoice_required, is_taxable, reimbursement_route, pay_component_code,
                                   gl_account_code, business_trip_required, is_active, created_by)
                            values (:t, :id, :code, :name, :cat, :rr, :vat, :tax, :route, :pc, :gl, :trip, :a, :actor)""")
                    .param("t", tenant()).param("id", id).param("code", v.code()).param("name", v.name())
                    .param("cat", v.category()).param("rr", v.receiptRequired()).param("vat", v.vatInvoiceRequired())
                    .param("tax", v.taxable()).param("route", v.reimbursementRoute()).param("pc", v.payComponentCode())
                    .param("gl", v.glAccountCode()).param("trip", v.businessTripRequired()).param("a", v.active())
                    .param("actor", actor()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "Expense type " + v.code() + " already exists");
        }
        return type(id);
    }

    /** The code never changes; a route change applies to claims submitted afterwards (lines copy the route). */
    @HrTransactional
    public TypeView updateType(UUID id, TypeInput in) {
        TypeView cur = type(id);
        if (in.version() == null || in.version() != cur.version()) {
            throw ExpenseSupport.stale();
        }
        TypeInput v = validated(in, cur.code());
        db.jdbc().sql("""
                        update hr.expense_type set name = :name, category = :cat, receipt_required = :rr,
                               vat_invoice_required = :vat, is_taxable = :tax, reimbursement_route = :route,
                               pay_component_code = :pc, gl_account_code = :gl, business_trip_required = :trip,
                               is_active = :a, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("name", v.name()).param("cat", v.category()).param("rr", v.receiptRequired())
                .param("vat", v.vatInvoiceRequired()).param("tax", v.taxable()).param("route", v.reimbursementRoute())
                .param("pc", v.payComponentCode()).param("gl", v.glAccountCode())
                .param("trip", v.businessTripRequired()).param("a", v.active()).param("actor", actor())
                .param("t", tenant()).param("id", id).update();
        return type(id);
    }

    private TypeInput validated(TypeInput in, String fixedCode) {
        String code = fixedCode != null ? fixedCode : upper(in.code());
        String name = trim(in.name());
        if (code == null || name == null) {
            throw ApiException.unprocessable("required", "Code and name are required");
        }
        String category = in.category() == null ? "OTHER" : upper(in.category());
        if (!CATEGORIES.contains(category)) {
            throw ApiException.unprocessable("invalid-category", "Category is one of " + CATEGORIES);
        }
        String route = in.reimbursementRoute() == null ? "FINANCE_EXPORT" : upper(in.reimbursementRoute());
        if (!List.of("PAYROLL", "FINANCE_EXPORT").contains(route)) {
            throw ApiException.unprocessable("invalid-route", "PAYROLL or FINANCE_EXPORT");
        }
        String component = upper(in.payComponentCode());
        if ("PAYROLL".equals(route) && component == null) {
            throw ApiException.unprocessable("pay-component-required",
                    "A type reimbursed through payroll names the pay component");
        }
        // PAY-P2C-07 (IN-17): Payroll checks the code is an active EARNING component today, not a locked system one;
        // the taxable flag of the type is not compared with the component's PIT flag (Payroll's flag wins at run time)
        if ("PAYROLL".equals(route) && !catalogue.isReimbursementComponent(component, clock.today())) {
            throw ApiException.unprocessable("unknown-pay-component", "Pay component " + component
                    + " is not an active earning component in Payroll");
        }
        return new TypeInput(code, name, category, in.receiptRequired() == null || in.receiptRequired(),
                Boolean.TRUE.equals(in.vatInvoiceRequired()), Boolean.TRUE.equals(in.taxable()), route,
                "PAYROLL".equals(route) ? component : null, trim(in.glAccountCode()),
                Boolean.TRUE.equals(in.businessTripRequired()), in.active() == null || in.active(), in.version());
    }

    private static TypeView type(ResultSet rs) throws SQLException {
        return new TypeView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getString("category"), rs.getBoolean("receipt_required"), rs.getBoolean("vat_invoice_required"),
                rs.getBoolean("is_taxable"), rs.getString("reimbursement_route"), rs.getString("pay_component_code"),
                rs.getString("gl_account_code"), rs.getBoolean("business_trip_required"), rs.getBoolean("is_active"),
                rs.getInt("version"));
    }

    // ================================================================================================ limits

    private static final String LIMIT_SELECT = """
            select l.*, t.code as type_code from hr.expense_policy_limit l
              join hr.expense_type t on t.tenant_id = l.tenant_id and t.id = l.expense_type_id""";

    @HrTransactional(readOnly = true)
    public List<LimitView> limits(UUID expenseTypeId) {
        return db.jdbc().sql(LIMIT_SELECT + " " + """
                         where l.tenant_id = :t and (cast(:ty as uuid) is null or l.expense_type_id = :ty)
                         order by t.code, l.valid_from""")
                .param("t", tenant()).param("ty", expenseTypeId).query((rs, n) -> limit(rs)).list();
    }

    @HrTransactional(readOnly = true)
    public LimitView limit(UUID id) {
        return db.jdbc().sql(LIMIT_SELECT + " where l.tenant_id = :t and l.id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> limit(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Expense limit", id));
    }

    @HrTransactional
    public LimitView createLimit(LimitInput in) {
        LimitInput v = validated(in);
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.expense_policy_limit (tenant_id, id, expense_type_id, legal_entity_id, grade_id,
                               trip_scope, basis, limit_amount, currency_code, enforcement, valid_from, valid_to,
                               created_by)
                        values (:t, :id, :ty, :le, :g, :sc, :b, :amt, :cur, :enf, :vf, :vt, :actor)""")
                .param("t", tenant()).param("id", id).param("ty", v.expenseTypeId()).param("le", v.legalEntityId())
                .param("g", v.gradeId()).param("sc", v.tripScope()).param("b", v.basis())
                .param("amt", v.limitAmount()).param("cur", v.currencyCode()).param("enf", v.enforcement())
                .param("vf", v.validFrom()).param("vt", v.validTo()).param("actor", actor()).update();
        return limit(id);
    }

    @HrTransactional
    public LimitView updateLimit(UUID id, LimitInput in) {
        LimitView cur = limit(id);
        if (in.version() == null || in.version() != cur.version()) {
            throw ExpenseSupport.stale();
        }
        LimitInput v = validated(new LimitInput(cur.expenseTypeId(), in.legalEntityId(), in.gradeId(), in.tripScope(),
                in.basis(), in.limitAmount(), in.currencyCode(), in.enforcement(), in.validFrom(), in.validTo(),
                in.version()));
        db.jdbc().sql("""
                        update hr.expense_policy_limit set legal_entity_id = :le, grade_id = :g, trip_scope = :sc,
                               basis = :b, limit_amount = :amt, currency_code = :cur, enforcement = :enf,
                               valid_from = :vf, valid_to = :vt, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("le", v.legalEntityId()).param("g", v.gradeId()).param("sc", v.tripScope())
                .param("b", v.basis()).param("amt", v.limitAmount()).param("cur", v.currencyCode())
                .param("enf", v.enforcement()).param("vf", v.validFrom()).param("vt", v.validTo())
                .param("actor", actor()).param("t", tenant()).param("id", id).update();
        return limit(id);
    }

    @HrTransactional
    public void deleteLimit(UUID id) {
        limit(id);
        db.jdbc().sql("delete from hr.expense_policy_limit where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).update();
    }

    private LimitInput validated(LimitInput in) {
        if (in.expenseTypeId() == null) {
            throw ApiException.unprocessable("expense-type-required", "Choose the expense type");
        }
        type(in.expenseTypeId());
        String scope = in.tripScope() == null ? "ANY" : upper(in.tripScope());
        if (!List.of("ANY", "DOMESTIC", "OVERSEAS").contains(scope)) {
            throw ApiException.unprocessable("invalid-trip-scope", "ANY, DOMESTIC or OVERSEAS");
        }
        String basis = upper(in.basis());
        if (!List.of("PER_ITEM", "PER_DAY", "PER_TRIP", "PER_MONTH").contains(basis)) {
            throw ApiException.unprocessable("invalid-basis", "PER_ITEM, PER_DAY, PER_TRIP or PER_MONTH");
        }
        String enforcement = in.enforcement() == null ? "WARN" : upper(in.enforcement());
        if (!List.of("WARN", "BLOCK").contains(enforcement)) {
            throw ApiException.unprocessable("invalid-enforcement", "WARN or BLOCK");
        }
        String currency = ExpenseSupport.currency(in.currencyCode());
        if (in.limitAmount() == null || in.limitAmount().signum() <= 0) {
            throw ApiException.unprocessable("invalid-amount", "The limit is a positive amount");
        }
        if (in.validFrom() == null || (in.validTo() != null && !in.validTo().isAfter(in.validFrom()))) {
            throw ApiException.unprocessable("invalid-period", "The limit starts before it ends");
        }
        return new LimitInput(in.expenseTypeId(), in.legalEntityId(), in.gradeId(), scope, basis,
                ExpenseRules.money(in.limitAmount(), currency), currency, enforcement, in.validFrom(), in.validTo(),
                in.version());
    }

    private static LimitView limit(ResultSet rs) throws SQLException {
        return new LimitView(rs.getObject("id", UUID.class), rs.getObject("expense_type_id", UUID.class),
                rs.getString("type_code"), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("grade_id", UUID.class), rs.getString("trip_scope"), rs.getString("basis"),
                rs.getBigDecimal("limit_amount"), rs.getString("currency_code"), rs.getString("enforcement"),
                ExpenseSupport.date(rs, "valid_from"), ExpenseSupport.date(rs, "valid_to"), rs.getInt("version"));
    }

    /** The limits of a type in the domain form, for the claim check. */
    List<Limit> domainLimits(UUID expenseTypeId) {
        return limits(expenseTypeId).stream().map(l -> new Limit(l.id(), l.legalEntityId(), l.gradeId(),
                l.tripScope(), l.basis(), l.limitAmount(), l.enforcement(), l.validFrom(), l.validTo())).toList();
    }
}

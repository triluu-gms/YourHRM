package vn.yourhrm.people.internal.application.expense;

import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.actor;
import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.tenant;
import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.trim;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.ExpenseReimbursementApproved;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.ApprovalSubjects;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.expense.BusinessTripProjection.TripView;
import vn.yourhrm.people.internal.application.expense.CashAdvanceService.AdvanceView;
import vn.yourhrm.people.internal.application.expense.ExpenseConfigService.TypeView;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules.Check;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules.Limit;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules.Settlement;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Expense claims (BR-PPL-110..113, process P10):
 * <ul>
 *   <li>a claim (ESS or HR on behalf) holds lines of expense types with the VAT e-invoice data; it may name one
 *       approved T&amp;A business trip (BR-PPL-113: lines within the trip dates, PER_DAY quantity within the trip days)
 *       and settle one paid cash advance (BR-PPL-111);</li>
 *   <li>on submit the policy is checked per line (receipt / e-invoice rules, the applicable limit; BLOCK refuses,
 *       WARN needs a reason) and the claim goes to the line manager ({@code hr.EXPENSE_CLAIM});</li>
 *   <li>on approval the advance still open is offset against the lines, the rest is reimbursed per the type's route:
 *       PAYROLL lines → {@code people.ExpenseReimbursementApproved}; FINANCE_EXPORT lines wait for the finance export
 *       file ({@link ExpenseExportService}); an advance larger than the claim leaves a receivable (BR-PPL-112).</li>
 * </ul>
 */
@Service
public class ExpenseClaimService {

    public record LineInput(UUID expenseTypeId, LocalDate expenseDate, String description, BigDecimal quantity,
            BigDecimal amount, BigDecimal vatAmount, String invoiceNo, String invoiceSeries, LocalDate invoiceDate,
            String sellerTaxCode, String sellerName, UUID receiptDocumentId, String overLimitReason) {
    }

    public record ClaimInput(UUID employmentId, String title, UUID businessTripId, UUID cashAdvanceId,
            String currencyCode, String note, List<LineInput> lines, Integer version) {
    }

    public record LineView(UUID id, int lineNo, UUID expenseTypeId, String expenseTypeCode, String expenseTypeName,
            LocalDate expenseDate, String description, BigDecimal quantity, BigDecimal amount, BigDecimal vatAmount,
            String invoiceNo, String invoiceSeries, LocalDate invoiceDate, String sellerTaxCode, String sellerName,
            UUID receiptDocumentId, BigDecimal limitAmount, boolean overLimit, String overLimitReason, String route,
            boolean taxable, String payComponentCode, BigDecimal offsetAmount, String reimbursementStatus,
            UUID exportBatchId) {
    }

    public record ClaimView(UUID id, String claimNo, UUID personId, UUID employmentId, String employeeNo,
            String employeeName, UUID legalEntityId, String title, UUID businessTripId, UUID cashAdvanceId,
            String cashAdvanceNo, UUID costCentreId, String currencyCode, BigDecimal totalAmount,
            BigDecimal advanceOffsetAmount, BigDecimal payableAmount, BigDecimal receivableAmount, String status,
            Instant submittedAt, Instant decidedAt, String note, UUID workflowInstanceId, int version,
            List<LineView> lines) {
    }

    /** A suggested line of a trip prefill: PER_DAY types with their allowance for the trip days. */
    public record Suggestion(UUID expenseTypeId, String expenseTypeCode, String expenseTypeName, BigDecimal quantity,
            BigDecimal limitPerDay, BigDecimal amount, String currencyCode) {
    }

    public record TripPrefill(TripView trip, List<Suggestion> suggestions, List<AdvanceView> openAdvances) {
    }

    static final String SELECT = """
            select c.*, e.employee_no, p.full_name, a.advance_no from hr.expense_claim c
              join hr.employment e on e.tenant_id = c.tenant_id and e.id = c.employment_id
              join hr.person p on p.tenant_id = c.tenant_id and p.id = c.person_id
              left join hr.cash_advance a on a.tenant_id = c.tenant_id and a.id = c.cash_advance_id""";

    static final String LINE_SELECT = """
            select l.*, t.code as type_code, t.name as type_name from hr.expense_line l
              join hr.expense_type t on t.tenant_id = l.tenant_id and t.id = l.expense_type_id""";

    private final HrDb db;
    private final HrOutbox outbox;
    private final EmployeeAccess access;
    private final SelfServiceScope self;
    private final WorkflowService workflow;
    private final ExpenseSupport support;
    private final ExpenseConfigService config;
    private final BusinessTripProjection trips;
    private final CashAdvanceService advances;
    private final BusinessClock clock;

    public ExpenseClaimService(HrDb db, HrOutbox outbox, EmployeeAccess access, SelfServiceScope self,
            WorkflowService workflow, ExpenseSupport support, ExpenseConfigService config,
            BusinessTripProjection trips, CashAdvanceService advances, BusinessClock clock) {
        this.db = db;
        this.outbox = outbox;
        this.access = access;
        this.self = self;
        this.workflow = workflow;
        this.support = support;
        this.config = config;
        this.trips = trips;
        this.advances = advances;
        this.clock = clock;
    }

    // ================================================================================================ reads

    @HrTransactional(readOnly = true)
    public List<ClaimView> list(String status) {
        LocalDate today = clock.today();
        var scope = access.scope(PeoplePermissions.EXPENSE_VIEW, today, "s");
        return db.jdbc().sql(SELECT + " " + """
                          left join lateral (select x.org_unit_id, x.location_id from hr.assignment x
                                where x.tenant_id = e.tenant_id and x.employment_id = e.id
                                  and x.assignment_type = 'PRIMARY' and x.superseded_at is null
                                order by (x.valid_during @> cast(:asOf as date)) desc, x.valid_from desc limit 1) pa on true
                         where c.tenant_id = :t and (cast(:st as text) is null or c.status = :st)
                           and""" + " " + scope.sql() + " order by c.created_at desc")
                .param("t", tenant()).param("st", status).param("asOf", today).params(scope.params())
                .query((rs, n) -> claim(rs, List.of())).list();
    }

    @HrTransactional(readOnly = true)
    public ClaimView get(UUID id) {
        ClaimView c = claim(id);
        access.require(PeoplePermissions.EXPENSE_VIEW, c.employmentId(), clock.today());
        return c;
    }

    @HrTransactional(readOnly = true)
    public List<ClaimView> mine() {
        List<UUID> mine = self.require(PeoplePermissions.ESS_VIEW).employmentIds();
        return db.jdbc().sql(SELECT + " where c.tenant_id = :t and c.employment_id in (:e) order by c.created_at desc")
                .param("t", tenant()).param("e", mine).query((rs, n) -> claim(rs, List.of())).list();
    }

    @HrTransactional(readOnly = true)
    public ClaimView myClaim(UUID id) {
        ClaimView c = claim(id);
        if (!self.require(PeoplePermissions.ESS_VIEW).employmentIds().contains(c.employmentId())) {
            throw ApiException.notFound("Expense claim", id);
        }
        return c;
    }

    /** The employee's approved trips (ESS) for a business-trip claim. */
    @HrTransactional(readOnly = true)
    public List<TripView> myTrips() {
        return trips.ofEmployments(self.require(PeoplePermissions.ESS_VIEW).employmentIds()).stream()
                .filter(t -> "APPROVED".equals(t.status())).toList();
    }

    /** BR-PPL-113: prefill of a claim from an approved trip (PER_DAY allowances, open advances of the trip). */
    @HrTransactional(readOnly = true)
    public TripPrefill prefill(UUID tripId, boolean asEmployee) {
        TripView trip = trips.trip(tripId);
        if (asEmployee) {
            if (!self.require(PeoplePermissions.ESS_VIEW).employmentIds().contains(trip.employmentId())) {
                throw ApiException.notFound("Business trip", tripId);
            }
        } else {
            access.require(PeoplePermissions.EXPENSE_VIEW, trip.employmentId(), clock.today());
        }
        ExpenseSupport.Employee emp = support.employee(trip.employmentId(), trip.startDate());
        List<Suggestion> out = new ArrayList<>();
        for (TypeView t : config.types(true)) {
            ExpenseRules.applicable(config.domainLimits(t.id()), trip.startDate(), emp.legalEntityId(),
                            emp.gradeId(), trip.overseas())
                    .filter(l -> "PER_DAY".equals(l.basis()))
                    .ifPresent(l -> out.add(new Suggestion(t.id(), t.code(), t.name(), trip.days(), l.amount(),
                            ExpenseRules.money(l.amount().multiply(trip.days()), "VND"), "VND")));
        }
        List<AdvanceView> open = db.jdbc().sql("""
                        select id from hr.cash_advance where tenant_id = :t and business_trip_id = :trip
                           and status = 'PAID'""")
                .param("t", tenant()).param("trip", tripId).query(UUID.class).list().stream()
                .map(advances::advance).toList();
        return new TripPrefill(trip, out, open);
    }

    // ================================================================================================ draft

    @HrTransactional
    public ClaimView create(ClaimInput in, boolean asEmployee) {
        LocalDate today = clock.today();
        UUID employment = employment(in.employmentId(), asEmployee, today);
        String title = trim(in.title());
        if (title == null) {
            throw ApiException.unprocessable("title-required", "Give the claim a title");
        }
        String currency = ExpenseSupport.currency(in.currencyCode());
        ExpenseSupport.Employee emp = support.employee(employment, today);
        UUID costCentre = emp.costCentreId();
        if (in.businessTripId() != null) {
            TripView trip = tripOf(in.businessTripId(), employment);
            costCentre = trip.costCentreId() != null ? trip.costCentreId() : costCentre;
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.expense_claim (tenant_id, id, claim_no, person_id, employment_id,
                               legal_entity_id, title, business_trip_id, cash_advance_id, cost_centre_id,
                               currency_code, note, created_by)
                        values (:t, :id, :no, :p, :e, :le, :title, :trip, :adv, :cc, :cur, :note, :actor)""")
                .param("t", tenant()).param("id", id)
                .param("no", support.nextNo("hr.expense_claim", "claim_no", "CP", today)).param("p", emp.personId())
                .param("e", employment).param("le", emp.legalEntityId()).param("title", title)
                .param("trip", in.businessTripId()).param("adv", in.cashAdvanceId()).param("cc", costCentre)
                .param("cur", currency).param("note", trim(in.note())).param("actor", actor()).update();
        if (in.cashAdvanceId() != null) {
            advanceOf(in.cashAdvanceId(), employment, id);
        }
        replaceLines(id, currency, in.lines());
        return claim(id);
    }

    /** Replaces the title, trip, advance, note and lines of a draft. */
    @HrTransactional
    public ClaimView update(UUID id, ClaimInput in, boolean asEmployee) {
        ClaimView c = owned(id, in.version(), asEmployee);
        if (!"DRAFT".equals(c.status())) {
            throw ApiException.conflict("claim-locked", "Only a draft claim changes");
        }
        String title = trim(in.title()) == null ? c.title() : trim(in.title());
        UUID costCentre = c.costCentreId();
        if (in.businessTripId() != null) {
            TripView trip = tripOf(in.businessTripId(), c.employmentId());
            costCentre = trip.costCentreId() != null ? trip.costCentreId() : costCentre;
        }
        if (in.cashAdvanceId() != null) {
            advanceOf(in.cashAdvanceId(), c.employmentId(), id);
        }
        db.jdbc().sql("""
                        update hr.expense_claim set title = :title, business_trip_id = :trip, cash_advance_id = :adv,
                               cost_centre_id = :cc, note = :note, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("title", title).param("trip", in.businessTripId()).param("adv", in.cashAdvanceId())
                .param("cc", costCentre).param("note", trim(in.note())).param("actor", actor())
                .param("t", tenant()).param("id", id).update();
        replaceLines(id, c.currencyCode(), in.lines());
        return claim(id);
    }

    private void replaceLines(UUID claimId, String currency, List<LineInput> lines) {
        db.jdbc().sql("delete from hr.expense_line where tenant_id = :t and claim_id = :c")
                .param("t", tenant()).param("c", claimId).update();
        int no = 0;
        BigDecimal total = BigDecimal.ZERO;
        for (LineInput l : lines == null ? List.<LineInput>of() : lines) {
            no++;
            if (l.expenseTypeId() == null || l.expenseDate() == null) {
                throw ApiException.unprocessable("line-incomplete", "Line " + no + ": type and date are required");
            }
            TypeView type = config.type(l.expenseTypeId());
            if (l.amount() == null || l.amount().signum() <= 0) {
                throw ApiException.unprocessable("invalid-amount", "Line " + no + ": the amount is positive");
            }
            BigDecimal amount = ExpenseRules.money(l.amount(), currency);
            BigDecimal vat = ExpenseRules.money(l.vatAmount(), currency);
            if (vat != null && (vat.signum() < 0 || vat.compareTo(amount) > 0)) {
                throw ApiException.unprocessable("invalid-vat", "Line " + no + ": the VAT lies within the amount");
            }
            BigDecimal qty = l.quantity() == null ? BigDecimal.ONE : l.quantity();
            if (qty.signum() <= 0) {
                throw ApiException.unprocessable("invalid-quantity", "Line " + no + ": the quantity is positive");
            }
            String taxCode = trim(l.sellerTaxCode());
            if (taxCode != null && !ExpenseRules.validTaxCode(taxCode)) {
                throw ApiException.unprocessable("invalid-seller-tax-code",
                        "Line " + no + ": the seller tax code has 10 digits (or 10-3 for a branch)");
            }
            db.jdbc().sql("""
                            insert into hr.expense_line (tenant_id, id, claim_id, line_no, expense_type_id,
                                   expense_date, description, quantity, amount, vat_amount, invoice_no,
                                   invoice_series, invoice_date, seller_tax_code, seller_name, receipt_document_id,
                                   over_limit_reason, route, is_taxable, pay_component_code, created_by)
                            values (:t, :id, :c, :no, :ty, :d, :desc, :q, :amt, :vat, :inv, :ser, :invd, :tax,
                                    :seller, :doc, :reason, :route, :taxable, :pc, :actor)""")
                    .param("t", tenant()).param("id", Ids.newId()).param("c", claimId).param("no", no)
                    .param("ty", type.id()).param("d", l.expenseDate()).param("desc", trim(l.description()))
                    .param("q", qty).param("amt", amount).param("vat", vat).param("inv", trim(l.invoiceNo()))
                    .param("ser", trim(l.invoiceSeries())).param("invd", l.invoiceDate()).param("tax", taxCode)
                    .param("seller", trim(l.sellerName())).param("doc", l.receiptDocumentId())
                    .param("reason", trim(l.overLimitReason())).param("route", type.reimbursementRoute())
                    .param("taxable", type.taxable()).param("pc", type.payComponentCode()).param("actor", actor())
                    .update();
            total = total.add(amount);
        }
        db.jdbc().sql("update hr.expense_claim set total_amount = :tot where tenant_id = :t and id = :id")
                .param("tot", total).param("t", tenant()).param("id", claimId).update();
    }

    // ================================================================================================ submit

    /** Checks the policy line by line and starts {@code hr.EXPENSE_CLAIM}. */
    @HrTransactional
    public ClaimView submit(UUID id, Integer version, boolean asEmployee) {
        ClaimView c = owned(id, version, asEmployee);
        if (!"DRAFT".equals(c.status())) {
            throw ApiException.conflict("invalid-status-transition", "Only a draft claim is submitted");
        }
        if (c.lines().isEmpty()) {
            throw ApiException.unprocessable("lines-required", "A claim has at least one line");
        }
        LocalDate today = clock.today();
        TripView trip = c.businessTripId() == null ? null : tripOf(c.businessTripId(), c.employmentId());
        AdvanceView advance = c.cashAdvanceId() == null ? null
                : advanceOf(c.cashAdvanceId(), c.employmentId(), c.id());
        int overLimit = 0;
        List<LineView> checked = new ArrayList<>();
        for (LineView l : c.lines()) {
            TypeView type = config.type(l.expenseTypeId());
            String at = "Line " + l.lineNo() + ": ";
            if (!type.active()) {
                throw ApiException.unprocessable("expense-type-inactive", at + type.code() + " is no longer used");
            }
            if (l.expenseDate().isAfter(today)) {
                throw ApiException.unprocessable("invalid-expense-date", at + "the expense date is not in the future");
            }
            if (type.businessTripRequired() && trip == null) {
                throw ApiException.unprocessable("business-trip-required", at + type.code()
                        + " is claimed for an approved business trip");
            }
            if (trip != null && (l.expenseDate().isBefore(trip.startDate()) || l.expenseDate().isAfter(trip.endDate()))) {
                throw ApiException.unprocessable("outside-business-trip", at + "the expense date lies within the trip "
                        + trip.startDate() + ".." + trip.endDate());
            }
            if (type.receiptRequired() && l.receiptDocumentId() == null) {
                throw ApiException.unprocessable("receipt-required", at + "attach the receipt");
            }
            if (type.vatInvoiceRequired() && (l.invoiceNo() == null || l.invoiceDate() == null
                    || l.sellerTaxCode() == null)) {
                throw ApiException.unprocessable("vat-invoice-required",
                        at + "the e-invoice number, date and seller tax code are required");
            }
            Check check = check(c, l, type, trip, checked);
            if (check.limit() != null && "PER_DAY".equals(check.limit().basis()) && trip != null) {
                BigDecimal days = sameTypeQuantity(checked, l.expenseTypeId()).add(l.quantity());
                if (days.compareTo(trip.days()) > 0) {
                    throw ApiException.unprocessable("quantity-above-trip-days", at + "at most " + trip.days()
                            + " day(s) for the trip");
                }
            }
            if (check.blocking()) {
                throw ApiException.unprocessable("over-limit", at + "above the limit " + check.allowed()
                        .toPlainString() + " " + c.currencyCode());
            }
            if (check.overLimit()) {
                overLimit++;
                if (l.overLimitReason() == null) {
                    throw ApiException.unprocessable("over-limit-reason-required", at + "above the limit "
                            + check.allowed().toPlainString() + "; give the reason");
                }
            }
            db.jdbc().sql("""
                            update hr.expense_line set limit_amount = :lim, over_limit = :over, route = :route,
                                   is_taxable = :tax, pay_component_code = :pc, updated_by = :actor
                             where tenant_id = :t and id = :id""")
                    .param("lim", check.allowed()).param("over", check.overLimit())
                    .param("route", type.reimbursementRoute()).param("tax", type.taxable())
                    .param("pc", type.payComponentCode()).param("actor", actor()).param("t", tenant())
                    .param("id", l.id()).update();
            checked.add(l);
        }
        Settlement s = ExpenseRules.settle(c.lines().stream().map(LineView::amount).toList(),
                advance == null ? null : advance.openAmount(), c.currencyCode());
        db.jdbc().sql("""
                        update hr.expense_claim set status = 'SUBMITTED', submitted_at = now(),
                               advance_offset_amount = :o, payable_amount = :pay, receivable_amount = :rec,
                               updated_by = :actor, version = version + 1 where tenant_id = :t and id = :id""")
                .param("o", s.offset()).param("pay", s.payable()).param("rec", s.receivable()).param("actor", actor())
                .param("t", tenant()).param("id", id).update();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("claimNo", c.claimNo());
        summary.put("title", c.title());
        summary.put("totalAmount", c.totalAmount().toPlainString());
        summary.put("currencyCode", c.currencyCode());
        summary.put("overLimitLines", overLimit);
        if (advance != null) {
            summary.put("advanceNo", advance.advanceNo());
        }
        ApprovalSubjects.ofEmployment(db, summary, c.employmentId());
        ExpenseSupport.Employee emp = support.employee(c.employmentId(), today);
        var started = workflow.start(new StartRequest(ExpenseCatalogues.PROCESS_CLAIM, ExpenseCatalogues.SUBJECT_CLAIM,
                id, c.version() + 1, "expense-claim:" + id, null, c.personId(), emp.legalEntityId(), emp.orgUnitId(),
                emp.locationId(), null, summary, Map.of("amount", c.totalAmount(), "overLimit", overLimit > 0),
                Map.of()));
        db.jdbc().sql("update hr.expense_claim set workflow_instance_id = :w where tenant_id = :t and id = :id")
                .param("w", started.instanceId()).param("t", tenant()).param("id", id).update();
        return claim(id);
    }

    private Check check(ClaimView c, LineView l, TypeView type, TripView trip, List<LineView> earlier) {
        ExpenseSupport.Employee emp = support.employee(c.employmentId(), l.expenseDate());
        List<Limit> limits = config.domainLimits(type.id());
        Limit limit = ExpenseRules.applicable(limits, l.expenseDate(), emp.legalEntityId(), emp.gradeId(),
                trip == null ? null : trip.overseas()).orElse(null);
        if (limit == null) {
            return ExpenseRules.check(null, l.amount(), l.quantity(), null, c.currencyCode());
        }
        BigDecimal used = BigDecimal.ZERO;
        if ("PER_TRIP".equals(limit.basis())) {
            used = earlier.stream().filter(x -> x.expenseTypeId().equals(type.id())).map(LineView::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (trip != null) {
                used = used.add(db.jdbc().sql("""
                                select coalesce(sum(l.amount), 0) from hr.expense_line l
                                  join hr.expense_claim c on c.tenant_id = l.tenant_id and c.id = l.claim_id
                                 where l.tenant_id = :t and c.business_trip_id = :trip and c.id <> :c
                                   and c.status in ('SUBMITTED','APPROVED') and l.expense_type_id = :ty""")
                        .param("t", tenant()).param("trip", trip.id()).param("c", c.id()).param("ty", type.id())
                        .query(BigDecimal.class).single());
            }
        } else if ("PER_MONTH".equals(limit.basis())) {
            LocalDate from = l.expenseDate().withDayOfMonth(1);
            LocalDate to = from.plusMonths(1);
            used = earlier.stream().filter(x -> x.expenseTypeId().equals(type.id())
                            && !x.expenseDate().isBefore(from) && x.expenseDate().isBefore(to))
                    .map(LineView::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            used = used.add(db.jdbc().sql("""
                            select coalesce(sum(l.amount), 0) from hr.expense_line l
                              join hr.expense_claim c on c.tenant_id = l.tenant_id and c.id = l.claim_id
                             where l.tenant_id = :t and c.employment_id = :e and c.id <> :c
                               and c.status in ('SUBMITTED','APPROVED') and l.expense_type_id = :ty
                               and l.expense_date >= :from and l.expense_date < :to""")
                    .param("t", tenant()).param("e", c.employmentId()).param("c", c.id()).param("ty", type.id())
                    .param("from", from).param("to", to).query(BigDecimal.class).single());
        }
        return ExpenseRules.check(limit, l.amount(), l.quantity(), used, c.currencyCode());
    }

    private static BigDecimal sameTypeQuantity(List<LineView> lines, UUID typeId) {
        return lines.stream().filter(x -> x.expenseTypeId().equals(typeId)).map(LineView::quantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // ================================================================================================ outcome

    /** Workflow outcome of {@code hr.EXPENSE_CLAIM}: approval settles the advance and routes the reimbursement. */
    @HrTransactional
    public Map<String, Object> applyOutcome(UUID id, String outcome) {
        ClaimView c = claim(id);
        if (!"SUBMITTED".equals(c.status())) {
            return Map.of("status", c.status(), "ignored", true);
        }
        if (!"APPROVED".equals(outcome)) {
            String to = "REJECTED".equals(outcome) ? "REJECTED" : "CANCELLED";
            setStatus(id, to);
            return Map.of("status", to);
        }
        AdvanceView advance = c.cashAdvanceId() == null ? null : advances.advance(c.cashAdvanceId());
        BigDecimal open = advance != null && "PAID".equals(advance.status()) ? advance.openAmount() : null;
        Settlement s = ExpenseRules.settle(c.lines().stream().map(LineView::amount).toList(), open,
                c.currencyCode());
        Map<String, ExpenseReimbursementApproved.Item> payroll = new LinkedHashMap<>();
        for (int i = 0; i < c.lines().size(); i++) {
            LineView l = c.lines().get(i);
            var a = s.lines().get(i);
            String st;
            if (a.reimbursed().signum() == 0) {
                st = "OFFSET";
            } else if ("PAYROLL".equals(l.route())) {
                st = "SENT_TO_PAYROLL";
                payroll.merge(l.payComponentCode() + "|" + l.taxable(),
                        new ExpenseReimbursementApproved.Item(l.payComponentCode(), l.taxable(), a.reimbursed()),
                        (x, y) -> new ExpenseReimbursementApproved.Item(x.payComponentCode(), x.taxable(),
                                x.amount().add(y.amount())));
            } else {
                st = "PENDING";
            }
            db.jdbc().sql("""
                            update hr.expense_line set offset_amount = :o, reimbursement_status = :st
                             where tenant_id = :t and id = :id""")
                    .param("o", a.offset()).param("st", st).param("t", tenant()).param("id", l.id()).update();
        }
        db.jdbc().sql("""
                        update hr.expense_claim set status = 'APPROVED', decided_at = now(),
                               advance_offset_amount = :o, payable_amount = :pay, receivable_amount = :rec,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("o", s.offset()).param("pay", s.payable()).param("rec", s.receivable())
                .param("t", tenant()).param("id", id).update();
        if (advance != null) {
            advances.settle(advance.id(), s.offset());
        }
        if (!payroll.isEmpty()) {
            List<ExpenseReimbursementApproved.Item> items = List.copyOf(payroll.values());
            outbox.publish(new ExpenseReimbursementApproved(tenant(), c.legalEntityId(), c.personId(),
                    c.employmentId(), clock.today(), c.id(), c.claimNo(), c.costCentreId(), c.currencyCode(),
                    items.stream().map(ExpenseReimbursementApproved.Item::amount).reduce(BigDecimal.ZERO,
                            BigDecimal::add), items));
        }
        return Map.of("status", "APPROVED", "payable", s.payable(), "receivable", s.receivable());
    }

    @HrTransactional
    public ClaimView cancel(UUID id, Integer version, boolean asEmployee) {
        ClaimView c = owned(id, version, asEmployee);
        if (!"DRAFT".equals(c.status())) {
            throw ApiException.conflict("invalid-status-transition", "Only a draft claim is cancelled; "
                    + "a submitted one is withdrawn in the approval inbox");
        }
        setStatus(id, "CANCELLED");
        return claim(id);
    }

    // ================================================================================================ helpers

    ClaimView claim(UUID id) {
        List<LineView> lines = db.jdbc().sql(LINE_SELECT + " where l.tenant_id = :t and l.claim_id = :c order by l.line_no")
                .param("t", tenant()).param("c", id).query((rs, n) -> line(rs)).list();
        return db.jdbc().sql(SELECT + " where c.tenant_id = :t and c.id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> claim(rs, lines)).optional()
                .orElseThrow(() -> ApiException.notFound("Expense claim", id));
    }

    private TripView tripOf(UUID tripId, UUID employmentId) {
        TripView trip = trips.trip(tripId);
        if (!trip.employmentId().equals(employmentId) || !"APPROVED".equals(trip.status())) {
            throw ApiException.unprocessable("invalid-business-trip", "Not an approved trip of the employee");
        }
        return trip;
    }

    private AdvanceView advanceOf(UUID advanceId, UUID employmentId, UUID claimId) {
        AdvanceView a = advances.advance(advanceId);
        if (!a.employmentId().equals(employmentId)) {
            throw ApiException.unprocessable("invalid-advance", "The advance belongs to another employee");
        }
        if (!"PAID".equals(a.status()) || a.openAmount().signum() <= 0) {
            throw ApiException.unprocessable("advance-not-open", "Only a paid advance still open is settled");
        }
        boolean other = db.jdbc().sql("""
                        select exists (select 1 from hr.expense_claim where tenant_id = :t and cash_advance_id = :a
                           and id <> :c and status in ('DRAFT','SUBMITTED','APPROVED'))""")
                .param("t", tenant()).param("a", advanceId).param("c", claimId).query(Boolean.class).single();
        if (other) {
            throw ApiException.conflict("advance-in-use", "Another claim already settles advance " + a.advanceNo());
        }
        return a;
    }

    private UUID employment(UUID requested, boolean asEmployee, LocalDate today) {
        if (asEmployee) {
            List<UUID> mine = self.require(PeoplePermissions.ESS_REQUEST).employmentIds();
            if (requested != null && !mine.contains(requested)) {
                throw ApiException.notFound("Employment", requested);
            }
            return requested != null ? requested : mine.getFirst();
        }
        if (requested == null) {
            throw ApiException.unprocessable("employment-required", "Name the employee");
        }
        access.require(PeoplePermissions.EXPENSE_UPDATE, requested, today);
        return requested;
    }

    private ClaimView owned(UUID id, Integer version, boolean asEmployee) {
        ClaimView c = claim(id);
        if (asEmployee) {
            if (!self.require(PeoplePermissions.ESS_REQUEST).employmentIds().contains(c.employmentId())) {
                throw ApiException.notFound("Expense claim", id);
            }
        } else {
            access.require(PeoplePermissions.EXPENSE_UPDATE, c.employmentId(), clock.today());
        }
        if (version == null || !Objects.equals(version, c.version())) {
            throw ExpenseSupport.stale();
        }
        return c;
    }

    private void setStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update hr.expense_claim set status = :st, decided_at = case when :st in ('APPROVED','REJECTED')
                               then now() else decided_at end, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("st", status).param("t", tenant()).param("id", id).update();
    }

    private static ClaimView claim(ResultSet rs, List<LineView> lines) throws SQLException {
        return new ClaimView(rs.getObject("id", UUID.class), rs.getString("claim_no"),
                rs.getObject("person_id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getString("employee_no"), rs.getString("full_name"), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("title"), rs.getObject("business_trip_id", UUID.class),
                rs.getObject("cash_advance_id", UUID.class), rs.getString("advance_no"),
                rs.getObject("cost_centre_id", UUID.class), rs.getString("currency_code"),
                rs.getBigDecimal("total_amount"), rs.getBigDecimal("advance_offset_amount"),
                rs.getBigDecimal("payable_amount"), rs.getBigDecimal("receivable_amount"), rs.getString("status"),
                ExpenseSupport.instant(rs, "submitted_at"), ExpenseSupport.instant(rs, "decided_at"),
                rs.getString("note"), rs.getObject("workflow_instance_id", UUID.class), rs.getInt("version"), lines);
    }

    static LineView line(ResultSet rs) throws SQLException {
        return new LineView(rs.getObject("id", UUID.class), rs.getInt("line_no"),
                rs.getObject("expense_type_id", UUID.class), rs.getString("type_code"), rs.getString("type_name"),
                ExpenseSupport.date(rs, "expense_date"), rs.getString("description"), rs.getBigDecimal("quantity"),
                rs.getBigDecimal("amount"), rs.getBigDecimal("vat_amount"), rs.getString("invoice_no"),
                rs.getString("invoice_series"), ExpenseSupport.date(rs, "invoice_date"),
                rs.getString("seller_tax_code"), rs.getString("seller_name"),
                rs.getObject("receipt_document_id", UUID.class), rs.getBigDecimal("limit_amount"),
                rs.getBoolean("over_limit"), rs.getString("over_limit_reason"), rs.getString("route"),
                rs.getBoolean("is_taxable"), rs.getString("pay_component_code"), rs.getBigDecimal("offset_amount"),
                rs.getString("reimbursement_status"), rs.getObject("export_batch_id", UUID.class));
    }
}

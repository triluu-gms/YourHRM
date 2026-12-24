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
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.ExpenseJobs;
import vn.yourhrm.people.api.AdvanceDeductionRequested;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.ApprovalSubjects;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Business cash advances (BR-PPL-111/112, process P10): request (ESS or HR on behalf) → line-manager approval
 * ({@code hr.CASH_ADVANCE}) → paid by finance → settled by expense claims and cash returned. An advance still open after
 * its settle-by date (or at termination) is sent to payroll for deduction ({@code people.AdvanceDeductionRequested})
 * only when the employee consented with the request; otherwise it stays on the overdue list for finance.
 */
@Service
public class CashAdvanceService implements ExpenseJobs {

    public record AdvanceInput(UUID employmentId, String purpose, BigDecimal amount, String currencyCode,
            LocalDate neededDate, LocalDate settleByDate, UUID businessTripId, Boolean deductionConsent, String note) {
    }

    public record AdvanceView(UUID id, String advanceNo, UUID personId, UUID employmentId, String employeeNo,
            String employeeName, UUID legalEntityId, UUID businessTripId, String purpose, BigDecimal amount,
            String currencyCode, LocalDate neededDate, LocalDate settleByDate, boolean deductionConsent,
            Instant deductionConsentAt, String status, LocalDate paidDate, String paidReference,
            BigDecimal settledAmount, BigDecimal returnedAmount, BigDecimal openAmount, boolean overdue,
            BigDecimal deductionAmount, Instant deductionRequestedAt, String deductionReason, String note,
            UUID workflowInstanceId, int version) {
    }

    static final String SELECT = """
            select a.*, e.employee_no, p.full_name from hr.cash_advance a
              join hr.employment e on e.tenant_id = a.tenant_id and e.id = a.employment_id
              join hr.person p on p.tenant_id = a.tenant_id and p.id = a.person_id""";

    private final HrDb db;
    private final HrOutbox outbox;
    private final EmployeeAccess access;
    private final SelfServiceScope self;
    private final WorkflowService workflow;
    private final ExpenseSupport support;
    private final BusinessTripProjection trips;
    private final BusinessClock clock;

    public CashAdvanceService(HrDb db, HrOutbox outbox, EmployeeAccess access, SelfServiceScope self,
            WorkflowService workflow, ExpenseSupport support, BusinessTripProjection trips, BusinessClock clock) {
        this.db = db;
        this.outbox = outbox;
        this.access = access;
        this.self = self;
        this.workflow = workflow;
        this.support = support;
        this.trips = trips;
        this.clock = clock;
    }

    // ================================================================================================ reads

    @HrTransactional(readOnly = true)
    public List<AdvanceView> list(String status, Boolean overdueOnly) {
        LocalDate today = clock.today();
        var scope = access.scope(PeoplePermissions.EXPENSE_VIEW, today, "s");
        return db.jdbc().sql(SELECT + " " + """
                          left join lateral (select x.org_unit_id, x.location_id from hr.assignment x
                                where x.tenant_id = e.tenant_id and x.employment_id = e.id
                                  and x.assignment_type = 'PRIMARY' and x.superseded_at is null
                                order by (x.valid_during @> cast(:asOf as date)) desc, x.valid_from desc limit 1) pa on true
                         where a.tenant_id = :t and (cast(:st as text) is null or a.status = :st)
                           and (not cast(:od as boolean) or (a.status = 'PAID' and a.settle_by_date < :asOf
                                and a.amount - a.settled_amount - a.returned_amount > 0))
                           and""" + " " + scope.sql() + " order by a.created_at desc")
                .param("t", tenant()).param("st", status).param("od", Boolean.TRUE.equals(overdueOnly))
                .param("asOf", today).params(scope.params()).query((rs, n) -> view(rs, today)).list();
    }

    @HrTransactional(readOnly = true)
    public AdvanceView get(UUID id) {
        AdvanceView a = advance(id);
        access.require(PeoplePermissions.EXPENSE_VIEW, a.employmentId(), clock.today());
        return a;
    }

    @HrTransactional(readOnly = true)
    public List<AdvanceView> mine() {
        List<UUID> mine = self.require(PeoplePermissions.ESS_VIEW).employmentIds();
        LocalDate today = clock.today();
        return db.jdbc().sql(SELECT + " where a.tenant_id = :t and a.employment_id in (:e) order by a.created_at desc")
                .param("t", tenant()).param("e", mine).query((rs, n) -> view(rs, today)).list();
    }

    @HrTransactional(readOnly = true)
    public AdvanceView myAdvance(UUID id) {
        AdvanceView a = advance(id);
        if (!self.require(PeoplePermissions.ESS_VIEW).employmentIds().contains(a.employmentId())) {
            throw ApiException.notFound("Cash advance", id);
        }
        return a;
    }

    // ================================================================================================ request

    /** HR on behalf ({@code employmentId} given, {@code hr.expense.update}) or the employee (ESS). */
    @HrTransactional
    public AdvanceView create(AdvanceInput in, boolean asEmployee) {
        LocalDate today = clock.today();
        UUID employment = employment(in.employmentId(), asEmployee, today);
        String purpose = trim(in.purpose());
        String currency = ExpenseSupport.currency(in.currencyCode());
        if (purpose == null) {
            throw ApiException.unprocessable("purpose-required", "State the purpose of the advance");
        }
        if (in.amount() == null || in.amount().signum() <= 0) {
            throw ApiException.unprocessable("invalid-amount", "The advance is a positive amount");
        }
        LocalDate settleBy = in.settleByDate();
        if (in.businessTripId() != null) {
            var trip = trips.trip(in.businessTripId());
            if (!trip.employmentId().equals(employment) || !"APPROVED".equals(trip.status())) {
                throw ApiException.unprocessable("invalid-business-trip", "Not an approved trip of the employee");
            }
            settleBy = settleBy == null ? trip.endDate().plusDays(30) : settleBy;
        }
        if (settleBy == null || settleBy.isBefore(today)) {
            throw ApiException.unprocessable("invalid-settle-by-date", "The settle-by date is today or later");
        }
        ExpenseSupport.Employee emp = support.employee(employment, today);
        boolean consent = Boolean.TRUE.equals(in.deductionConsent());
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.cash_advance (tenant_id, id, advance_no, person_id, employment_id,
                               legal_entity_id, business_trip_id, purpose, amount, currency_code, needed_date,
                               settle_by_date, deduction_consent, deduction_consent_at, deduction_consent_ref, note,
                               created_by)
                        values (:t, :id, :no, :p, :e, :le, :trip, :purpose, :amt, :cur, :need, :settle, :consent,
                                :consentAt, :consentRef, :note, :actor)""")
                .param("t", tenant()).param("id", id)
                .param("no", support.nextNo("hr.cash_advance", "advance_no", "TU", today)).param("p", emp.personId())
                .param("e", employment).param("le", emp.legalEntityId()).param("trip", in.businessTripId())
                .param("purpose", purpose).param("amt", ExpenseRules.money(in.amount(), currency))
                .param("cur", currency).param("need", in.neededDate()).param("settle", settleBy)
                .param("consent", consent)
                .param("consentAt", consent ? java.time.OffsetDateTime.now() : null)
                // PPL-INTEGRATE: SaaS consent registry (BR-SAAS privacy) - record the deduction consent there and keep
                // its id here; until then the reference names the advance and the consenting user
                .param("consentRef", consent ? "hr.cash_advance:" + id + ":user:" + actor() : null)
                .param("note", trim(in.note())).param("actor", actor()).update();
        return advance(id);
    }

    @HrTransactional
    public AdvanceView submit(UUID id, Integer version, boolean asEmployee) {
        AdvanceView a = owned(id, version, asEmployee);
        if (!"DRAFT".equals(a.status())) {
            throw ApiException.conflict("invalid-status-transition", "Only a draft advance is submitted");
        }
        db.jdbc().sql("""
                        update hr.cash_advance set status = 'SUBMITTED', submitted_at = now(), updated_by = :actor,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("actor", actor()).param("t", tenant()).param("id", id).update();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("advanceNo", a.advanceNo());
        summary.put("purpose", a.purpose());
        summary.put("settleByDate", a.settleByDate().toString());
        ApprovalSubjects.ofEmployment(db, summary, a.employmentId());
        ExpenseSupport.Employee emp = support.employee(a.employmentId(), clock.today());
        var started = workflow.start(new StartRequest(ExpenseCatalogues.PROCESS_ADVANCE,
                ExpenseCatalogues.SUBJECT_ADVANCE, id, a.version() + 1, "cash-advance:" + id, null, a.personId(),
                emp.legalEntityId(), emp.orgUnitId(), emp.locationId(), null, summary,
                Map.of("amount", a.amount()), Map.of()));
        db.jdbc().sql("update hr.cash_advance set workflow_instance_id = :w where tenant_id = :t and id = :id")
                .param("w", started.instanceId()).param("t", tenant()).param("id", id).update();
        return advance(id);
    }

    /** Workflow outcome of {@code hr.CASH_ADVANCE}. */
    @HrTransactional
    public Map<String, Object> applyOutcome(UUID id, String outcome) {
        AdvanceView a = advance(id);
        if (!"SUBMITTED".equals(a.status())) {
            return Map.of("status", a.status(), "ignored", true);
        }
        String to = switch (outcome == null ? "" : outcome) {
            case "APPROVED" -> "APPROVED";
            case "REJECTED" -> "REJECTED";
            default -> "CANCELLED";
        };
        db.jdbc().sql("""
                        update hr.cash_advance set status = :st, decided_at = now(), version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("st", to).param("t", tenant()).param("id", id).update();
        return Map.of("status", to);
    }

    @HrTransactional
    public AdvanceView cancel(UUID id, Integer version, boolean asEmployee) {
        AdvanceView a = owned(id, version, asEmployee);
        if (!List.of("DRAFT", "APPROVED").contains(a.status())) {
            throw ApiException.conflict("invalid-status-transition",
                    "Only a draft or an approved advance not yet paid is cancelled");
        }
        setStatus(id, "CANCELLED");
        return advance(id);
    }

    // ================================================================================================ finance

    /** Finance paid the advance (cash / transfer outside the system): APPROVED → PAID. */
    @HrTransactional
    public AdvanceView pay(UUID id, LocalDate paidDate, String reference, Integer version) {
        AdvanceView a = managed(id, version);
        if (!"APPROVED".equals(a.status())) {
            throw ApiException.conflict("invalid-status-transition", "Only an approved advance is paid");
        }
        if (paidDate == null || paidDate.isAfter(clock.today())) {
            throw ApiException.unprocessable("invalid-paid-date", "The payment date is required, not in the future");
        }
        db.jdbc().sql("""
                        update hr.cash_advance set status = 'PAID', paid_date = :d, paid_reference = :ref,
                               updated_by = :actor, version = version + 1 where tenant_id = :t and id = :id""")
                .param("d", paidDate).param("ref", trim(reference)).param("actor", actor()).param("t", tenant())
                .param("id", id).update();
        return advance(id);
    }

    /** The employee returned unspent cash; the advance is SETTLED when nothing is left open. */
    @HrTransactional
    public AdvanceView recordReturn(UUID id, BigDecimal amount, Integer version) {
        AdvanceView a = managed(id, version);
        if (!"PAID".equals(a.status())) {
            throw ApiException.conflict("invalid-status-transition", "Cash is returned on a paid, open advance");
        }
        if (amount == null || amount.signum() <= 0 || amount.compareTo(a.openAmount()) > 0) {
            throw ApiException.unprocessable("invalid-amount", "The return lies between 0 and the open "
                    + a.openAmount().toPlainString());
        }
        db.jdbc().sql("""
                        update hr.cash_advance set returned_amount = returned_amount + :amt, updated_by = :actor,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("amt", ExpenseRules.money(amount, a.currencyCode())).param("actor", actor())
                .param("t", tenant()).param("id", id).update();
        settleIfClosed(id);
        return advance(id);
    }

    /** Sends one overdue advance to payroll for deduction (consent required). */
    @HrTransactional
    public AdvanceView requestDeduction(UUID id, Integer version) {
        AdvanceView a = managed(id, version);
        if (!a.overdue()) {
            throw ApiException.conflict("not-overdue", "Only an advance open after its settle-by date is deducted");
        }
        if (!a.deductionConsent()) {
            throw ApiException.unprocessable("deduction-consent-missing",
                    "The employee did not consent to a payroll deduction; settle with the employee directly");
        }
        requestDeduction(a, "OVERDUE", clock.today());
        return advance(id);
    }

    /**
     * Sends every overdue advance with consent in the caller's scope to payroll; returns the advances sent. The daily
     * job does the same for the whole tenant ({@link #requestOverdueDeductionsDue}).
     */
    @HrTransactional
    public List<AdvanceView> requestOverdueDeductions() {
        List<AdvanceView> sent = new ArrayList<>();
        LocalDate today = clock.today();
        for (AdvanceView a : list("PAID", true)) {
            if (a.deductionConsent() && access.can(PeoplePermissions.EXPENSE_UPDATE, a.employmentId(), today)) {
                requestDeduction(a, "OVERDUE", today);
                sent.add(advance(a.id()));
            }
        }
        return sent;
    }

    /**
     * Daily job step ({@code PeopleDailyJob}, no user): every advance of the tenant that is overdue on {@code today},
     * still open and with the employee's deduction consent goes to payroll. Returns the number sent; idempotent (a sent
     * advance is no longer PAID).
     */
    @Override
    @HrTransactional
    public int requestOverdueDeductionsDue(LocalDate today) {
        List<AdvanceView> due = db.jdbc().sql(SELECT + " " + """
                         where a.tenant_id = :t and a.status = 'PAID' and a.settle_by_date < :d
                           and a.amount - a.settled_amount - a.returned_amount > 0 and a.deduction_consent""")
                .param("t", tenant()).param("d", today).query((rs, n) -> view(rs, today)).list();
        due.forEach(a -> requestDeduction(a, "OVERDUE", today));
        return due.size();
    }

    /** Termination scheduled: open paid advances with consent are deducted in the final settlement. */
    void onTerminationScheduled(UUID employmentId, LocalDate terminationDate) {
        LocalDate today = clock.today();
        for (AdvanceView a : db.jdbc().sql(SELECT + " " + """
                         where a.tenant_id = :t and a.employment_id = :e and a.status = 'PAID'
                           and a.amount - a.settled_amount - a.returned_amount > 0 and a.deduction_consent""")
                .param("t", tenant()).param("e", employmentId).query((rs, n) -> view(rs, today)).list()) {
            requestDeduction(a, "TERMINATION", terminationDate);
        }
    }

    private void requestDeduction(AdvanceView a, String reason, LocalDate effective) {
        BigDecimal amount = ExpenseRules.money(a.openAmount(), a.currencyCode());
        db.jdbc().sql("""
                        update hr.cash_advance set status = 'DEDUCTION_REQUESTED', deduction_amount = :amt,
                               deduction_requested_at = now(), deduction_reason = :r, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("amt", amount).param("r", reason).param("t", tenant()).param("id", a.id()).update();
        outbox.publish(new AdvanceDeductionRequested(tenant(), a.legalEntityId(), a.personId(), a.employmentId(),
                effective, a.id(), a.advanceNo(), amount, a.currencyCode(), reason,
                db.jdbc().sql("select deduction_consent_ref from hr.cash_advance where tenant_id = :t and id = :id")
                        .param("t", tenant()).param("id", a.id()).query(String.class).single(),
                a.deductionConsentAt()));
    }

    // ================================================================================================ settlement

    /** An approved claim settled {@code offset} of the advance. */
    void settle(UUID id, BigDecimal offset) {
        if (offset.signum() == 0) {
            return;
        }
        db.jdbc().sql("""
                        update hr.cash_advance set settled_amount = settled_amount + :o, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("o", offset).param("t", tenant()).param("id", id).update();
        settleIfClosed(id);
    }

    private void settleIfClosed(UUID id) {
        db.jdbc().sql("""
                        update hr.cash_advance set status = 'SETTLED' where tenant_id = :t and id = :id
                           and status = 'PAID' and amount - settled_amount - returned_amount <= 0""")
                .param("t", tenant()).param("id", id).update();
    }

    // ================================================================================================ helpers

    AdvanceView advance(UUID id) {
        LocalDate today = clock.today();
        return db.jdbc().sql(SELECT + " where a.tenant_id = :t and a.id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> view(rs, today)).optional()
                .orElseThrow(() -> ApiException.notFound("Cash advance", id));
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

    private AdvanceView owned(UUID id, Integer version, boolean asEmployee) {
        AdvanceView a = advance(id);
        if (asEmployee) {
            if (!self.require(PeoplePermissions.ESS_REQUEST).employmentIds().contains(a.employmentId())) {
                throw ApiException.notFound("Cash advance", id);
            }
        } else {
            access.require(PeoplePermissions.EXPENSE_UPDATE, a.employmentId(), clock.today());
        }
        if (version == null || version != a.version()) {
            throw ExpenseSupport.stale();
        }
        return a;
    }

    private AdvanceView managed(UUID id, Integer version) {
        return owned(id, version, false);
    }

    private void setStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update hr.cash_advance set status = :st, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("st", status).param("actor", actor()).param("t", tenant()).param("id", id).update();
    }

    private static AdvanceView view(ResultSet rs, LocalDate today) throws SQLException {
        BigDecimal amount = rs.getBigDecimal("amount");
        BigDecimal settled = rs.getBigDecimal("settled_amount");
        BigDecimal returned = rs.getBigDecimal("returned_amount");
        String status = rs.getString("status");
        BigDecimal open = List.of("PAID", "DEDUCTION_REQUESTED").contains(status)
                ? amount.subtract(settled).subtract(returned).max(BigDecimal.ZERO) : BigDecimal.ZERO;
        LocalDate settleBy = ExpenseSupport.date(rs, "settle_by_date");
        return new AdvanceView(rs.getObject("id", UUID.class), rs.getString("advance_no"),
                rs.getObject("person_id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getString("employee_no"), rs.getString("full_name"), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("business_trip_id", UUID.class), rs.getString("purpose"), amount,
                rs.getString("currency_code"), ExpenseSupport.date(rs, "needed_date"), settleBy,
                rs.getBoolean("deduction_consent"), ExpenseSupport.instant(rs, "deduction_consent_at"), status,
                ExpenseSupport.date(rs, "paid_date"), rs.getString("paid_reference"), settled, returned, open,
                "PAID".equals(status) && open.signum() > 0 && settleBy.isBefore(today),
                rs.getBigDecimal("deduction_amount"), ExpenseSupport.instant(rs, "deduction_requested_at"),
                rs.getString("deduction_reason"), rs.getString("note"),
                rs.getObject("workflow_instance_id", UUID.class), rs.getInt("version"));
    }
}

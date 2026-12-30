package vn.yourhrm.payroll.internal.application.loan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Deduction;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Recovery;
import vn.yourhrm.payroll.internal.domain.loan.LoanInterest;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanInterestStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanInterestStore.Reschedule;
import vn.yourhrm.payroll.internal.infra.loan.LoanInterestStore.Row;
import vn.yourhrm.payroll.internal.infra.loan.LoanInterestStore.Term;
import vn.yourhrm.payroll.internal.infra.loan.LoanInterestStore.Txn;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Instalment;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Loan;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Interest-bearing loans (BR-PAY-091 P2, Dev4 pay-p2). C&amp;B sets the interest terms of a DRAFT loan of type LOAN
 * (method FLAT / REDUCING, annual rate, optional benchmark rate, the DEDUCTION component of the interest line); the
 * interest of each instalment is computed at once ({@link LoanInterest}) and kept apart from the principal, so the
 * payslip shows "Lãi khoản vay" next to the instalment.
 * <ul>
 * <li>Recovery: the interest of the instalments due by the period (open, principal not waived nor repaid early) is a
 * deduction of its own (source {@value #SOURCE}, order type LOAN, before the principal), fed to the kernel by
 * {@link RecoverySource}; what an approved run recovered is recorded by {@link RecoveryLedger} through
 * {@link #recordApproved} and taken back by {@link #reverseRun}. Interest is not settled on exit (it is not yet due).</li>
 * <li>Early repayment of a REDUCING loan (decision PAY-P2-28): spread over the open instalments, then the interest
 * of the later instalments is recomputed on the new open principal ({@link #afterPrepayment}); FLAT loans keep their
 * interest (the instalments repaid early lose theirs, as before).</li>
 * <li>Taxable benefit of a preferential rate: computed per instalment (benchmark - rate) for information only
 * {@code [verify-legal]}; it does not enter PIT (open decision, status report).</li>
 * </ul>
 */
@Service
public class LoanInterestService {

    public static final String SOURCE = "LOAN_INTEREST";

    public record TermRequest(String method, BigDecimal annualRatePct, BigDecimal benchmarkRatePct,
            String componentCode) {
    }

    public record InterestView(UUID loanId, String method, BigDecimal annualRatePct, BigDecimal benchmarkRatePct,
            String componentCode, BigDecimal totalInterest, BigDecimal paidInterest, BigDecimal openInterest,
            BigDecimal totalBenefit, List<Row> schedule, List<Txn> transactions, List<Reschedule> reschedules) {
    }

    private final LoanInterestStore store;
    private final LoanStore loans;
    private final DeductionStore deductions;
    private final AuthorizationService authz;
    private final PayAccess access;

    LoanInterestService(LoanInterestStore store, LoanStore loans, DeductionStore deductions,
            AuthorizationService authz, PayAccess access) {
        this.store = store;
        this.loans = loans;
        this.deductions = deductions;
        this.authz = authz;
        this.access = access;
    }

    // ============================================================================================ C&B

    @PayTransactional
    public InterestView setTerms(UUID loanId, TermRequest r) {
        Loan l = loan(loanId, PayrollPermissions.LOAN_UPDATE, true);
        requireDraftLoan(l);
        String method = r == null || r.method() == null ? null : r.method().strip().toUpperCase(Locale.ROOT);
        if (!LoanInterest.FLAT.equals(method) && !LoanInterest.REDUCING.equals(method)) {
            throw ApiException.unprocessable("invalid-interest-method", "The interest method is FLAT or REDUCING");
        }
        BigDecimal rate = r.annualRatePct();
        BigDecimal bench = r.benchmarkRatePct();
        if (rate == null || rate.signum() <= 0 || rate.compareTo(BigDecimal.valueOf(100)) > 0
                || bench != null && (bench.signum() < 0 || bench.compareTo(BigDecimal.valueOf(100)) > 0)) {
            throw ApiException.unprocessable("invalid-interest-rate", "Rates are % per year in (0, 100]");
        }
        String code = r.componentCode() == null || r.componentCode().isBlank() ? null : r.componentCode().strip();
        Object[] c = code == null ? null : deductions.component(code).orElse(null);
        if (c == null || !"DEDUCTION".equals(c[1]) || !"ACTIVE".equals(c[2])) {
            throw ApiException.unprocessable("invalid-deduction-component", "The interest line needs an active"
                    + " DEDUCTION component");
        }
        List<BigDecimal> principals = loans.schedule(loanId).stream().map(Instalment::principal).toList();
        List<Object[]> rows = new ArrayList<>();
        for (LoanInterest.Row x : LoanInterest.schedule(principals, method, rate, bench)) {
            rows.add(new Object[] {x.installmentNo(), x.interest(), x.benefit()});
        }
        store.replace(loanId, method, rate, bench, (UUID) c[0], rows);
        return view(loanId);
    }

    @PayTransactional
    public void removeTerms(UUID loanId) {
        Loan l = loan(loanId, PayrollPermissions.LOAN_UPDATE, true);
        requireDraftLoan(l);
        store.delete(loanId);
    }

    @PayTransactional(readOnly = true)
    public InterestView get(UUID loanId) {
        loan(loanId, PayrollPermissions.LOAN_VIEW, false);
        return view(loanId);
    }

    // ============================================================================================ early repayment

    /** Whether the loan bears REDUCING-balance interest (its early repayments are spread, PAY-P2-28). */
    boolean reducing(UUID loanId) {
        return store.term(loanId).map(t -> LoanInterest.REDUCING.equals(t.method())).orElse(false);
    }

    /**
     * Decision PAY-P2-28: after a partial early repayment of a REDUCING loan (already spread over the open instalments
     * by {@link LoanLedger#allocateProRata}), the interest of every instalment due after the repayment month that is
     * still SCHEDULED (nothing recovered yet) is recomputed on the principal now open from that instalment on
     * ({@link LoanInterest#reducingOnOpen}); the schedule before and after is kept in
     * {@code pay.loan_interest_reschedule}. Interest already due (the repayment month and earlier), partly or fully
     * recovered, or waived is left as it is. Nothing happens for FLAT loans or loans without interest.
     */
    void afterPrepayment(UUID loanId, LocalDate date, BigDecimal amount) {
        Term t = store.term(loanId).orElse(null);
        if (t == null || !LoanInterest.REDUCING.equals(t.method())) {
            return;
        }
        LocalDate month = date.withDayOfMonth(1);
        List<Row> rows = store.schedule(loanId);
        List<BigDecimal> open = rows.stream().map(r -> "WAIVED".equals(r.principalStatus()) ? BigDecimal.ZERO
                : r.principalOpen()).toList();
        List<LoanInterest.Row> fresh = LoanInterest.reducingOnOpen(open, t.annualRatePct(), t.benchmarkRatePct());
        StringBuilder before = new StringBuilder("[");
        StringBuilder after = new StringBuilder("[");
        BigDecimal sumBefore = BigDecimal.ZERO;
        BigDecimal sumAfter = BigDecimal.ZERO;
        LocalDate from = null;
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (!r.dueMonth().isAfter(month) || !"SCHEDULED".equals(r.status()) || r.paid().signum() != 0) {
                continue;
            }
            LoanInterest.Row x = fresh.get(i);
            if (x.interest().compareTo(r.interest()) == 0 && x.benefit().compareTo(r.benefit()) == 0) {
                continue;
            }
            store.setAmounts(r.id(), x.interest(), x.benefit());
            from = from == null ? r.dueMonth() : from;
            sumBefore = sumBefore.add(r.interest());
            sumAfter = sumAfter.add(x.interest());
            entry(before, r.installmentNo(), r.interest(), r.benefit());
            entry(after, r.installmentNo(), x.interest(), x.benefit());
        }
        if (from != null) {
            store.insertReschedule(loanId, "PREPAYMENT", amount, date, from, sumBefore, sumAfter,
                    before.append(']').toString(), after.append(']').toString());
        }
    }

    private static void entry(StringBuilder sb, int no, BigDecimal interest, BigDecimal benefit) {
        sb.append(sb.length() > 1 ? "," : "").append("{\"installmentNo\":").append(no).append(",\"interest\":")
                .append(interest.toPlainString()).append(",\"benefit\":").append(benefit.toPlainString()).append('}');
    }

    // ============================================================================================ run hooks

    /** The interest deduction of an ACTIVE loan in the period, or none. */
    Deduction deduction(Loan l, LocalDate month) {
        if (!"ACTIVE".equals(l.status())) {
            return null;
        }
        Term t = store.term(l.id()).orElse(null);
        if (t == null) {
            return null;
        }
        BigDecimal due = due(store.schedule(l.id()), month).stream().map(Row::open)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (due.signum() <= 0) {
            return null;
        }
        return new Deduction(l.id().toString(), SOURCE, "LOAN", t.componentCode(), "Lãi khoản vay " + l.loanNo(), 0,
                due, null, null, null, due, false);
    }

    /** Interest rows due by {@code month}: open, not waived, principal not waived nor repaid outside payroll. */
    static List<Row> due(List<Row> rows, LocalDate month) {
        return rows.stream().filter(r -> !r.dueMonth().isAfter(month) && r.open().signum() > 0
                && !"WAIVED".equals(r.status()) && !"WAIVED".equals(r.principalStatus())
                && !(r.principalOpen().signum() == 0 && r.principalRunId() == null)).toList();
    }

    void recordApproved(UUID runId, UUID loanId, LocalDate month, Recovery r) {
        if (recorded(store.ofRun(runId), loanId)) {
            return;
        }
        BigDecimal left = r.recovered();
        StringBuilder alloc = new StringBuilder("[");
        for (Row x : due(store.schedule(loanId), month)) {
            BigDecimal take = left.min(x.open());
            BigDecimal paid = x.paid().add(take);
            String status = paid.compareTo(x.interest()) >= 0 ? "PAID" : take.signum() > 0 ? "PARTIAL" : "CARRIED";
            store.setPaid(x.id(), paid, status, take.signum() > 0 ? runId : x.principalRunId());
            if (take.signum() > 0) {
                alloc.append(alloc.length() > 1 ? "," : "").append("{\"installmentNo\":").append(x.installmentNo())
                        .append(",\"amount\":").append(take.toPlainString()).append('}');
                left = left.subtract(take);
            }
        }
        store.insertTxn(loanId, "PAYROLL", month, r.recovered(), runId, alloc.append(']').toString());
    }

    void reverseRun(UUID runId) {
        List<Txn> txns = store.ofRun(runId);
        java.util.Map<UUID, Txn> last = new java.util.LinkedHashMap<>();
        txns.stream().filter(t -> "PAYROLL".equals(t.type())).forEach(t -> last.put(t.loanId(), t));
        for (Txn t : last.values()) {
            if (!recorded(txns, t.loanId())) {
                continue;
            }
            List<Row> rows = store.schedule(t.loanId());
            java.util.regex.Matcher m = ALLOC.matcher(t.allocationsJson());
            while (m.find()) {
                int no = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(4));
                BigDecimal amount = new BigDecimal(m.group(2) != null ? m.group(2) : m.group(3));
                rows.stream().filter(x -> x.installmentNo() == no).findFirst().ifPresent(x -> {
                    BigDecimal paid = x.paid().subtract(amount).max(BigDecimal.ZERO);
                    store.setPaid(x.id(), paid, paid.signum() == 0 ? "SCHEDULED" : "PARTIAL", null);
                });
            }
            store.insertTxn(t.loanId(), "REVERSAL", t.periodMonth(), t.amount(), runId, t.allocationsJson());
        }
    }

    /** One allocation object of the ledger JSON, keys in either order (jsonb reorders them). */
    private static final java.util.regex.Pattern ALLOC = java.util.regex.Pattern.compile(
            "\\{\\s*\"installmentNo\"\\s*:\\s*(\\d+)\\s*,\\s*\"amount\"\\s*:\\s*([0-9.]+)\\s*}"
                    + "|\\{\\s*\"amount\"\\s*:\\s*([0-9.]+)\\s*,\\s*\"installmentNo\"\\s*:\\s*(\\d+)\\s*}");

    private static boolean recorded(List<Txn> runTxns, UUID loanId) {
        long payroll = runTxns.stream().filter(t -> t.loanId().equals(loanId) && "PAYROLL".equals(t.type())).count();
        long reversal = runTxns.stream().filter(t -> t.loanId().equals(loanId) && "REVERSAL".equals(t.type()))
                .count();
        return payroll > reversal;
    }

    // ============================================================================================ internals

    private InterestView view(UUID loanId) {
        Term t = store.term(loanId).orElse(null);
        if (t == null) {
            return new InterestView(loanId, null, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, List.of(), List.of(), List.of());
        }
        List<Row> rows = store.schedule(loanId);
        BigDecimal total = rows.stream().map(Row::interest).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal paid = rows.stream().map(Row::paid).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal benefit = rows.stream().map(Row::benefit).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new InterestView(loanId, t.method(), t.annualRatePct(), t.benchmarkRatePct(), t.componentCode(), total,
                paid, total.subtract(paid), benefit, rows, store.ofLoan(loanId), store.reschedules(loanId));
    }

    private static void requireDraftLoan(Loan l) {
        if (!"LOAN".equals(l.loanType())) {
            throw ApiException.unprocessable("interest-on-loans-only", "Only a LOAN bears interest (not an advance)");
        }
        if (!"DRAFT".equals(l.status())) {
            throw ApiException.conflict("invalid-loan-status", "Interest terms are set on a DRAFT loan (it is "
                    + l.status() + ")");
        }
    }

    private Loan loan(UUID id, String permission, boolean forUpdate) {
        Loan l = loans.find(id, forUpdate).orElse(null);
        if (l == null || !authz.can(permission, new AuthorizationTarget.LegalEntity(l.legalEntityId()))
                || !access.employmentVisible(l.employmentId(), PayAccess.EVER)) {
            throw ApiException.notFound("loan", id);
        }
        return l;
    }
}

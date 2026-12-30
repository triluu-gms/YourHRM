package vn.yourhrm.payroll.internal.application.sidebt;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.application.siretro.SiRetroService;
import vn.yourhrm.payroll.internal.domain.sidebt.SiLiability;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.sidebt.SiDebtStore;
import vn.yourhrm.payroll.internal.infra.sidebt.SiDebtStore.EmployeeDebt;
import vn.yourhrm.payroll.internal.infra.sidebt.SiDebtStore.Payment;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * SI liabilities of a legal entity by contribution month (BR-PAY-049, Payroll phase 2):
 * <ul>
 * <li><b>Report</b> ({@link #report}): payable from Payroll's SI history (current rows, CONTRIBUTE, SI/HI/UI/OA_OD;
 * trade union is paid elsewhere), paid from the recorded payments to VSS, outstanding, estimated late-payment
 * interest past the due date ({@link SiLiability}, legal values of {@link SiRetroService#RATE_KEY} /
 * {@link SiRetroService#DUE_KEY}, {@code [verify-legal]}), the interest of the month's retro adjustments (BR-PAY-048)
 * and the open employee arrears. VSS's notice (C12-TS) stays authoritative: these are Payroll's own figures.</li>
 * <li><b>Payments</b>: recorded per contribution month; a wrong one is cancelled with a reason.</li>
 * <li><b>Employee arrears</b>: the employee share a month's net could not cover; recovered automatically by a
 * later run ({@link SiArrearsRecovery}, PAY-P2C-01) or by hand (cash), or waived with a reason.</li>
 * </ul>
 * {@code pay.si_debt.view} to read, {@code pay.si_debt.update} to write, on the legal entity.
 */
@Service
public class SiDebtService {

    /** At most 36 months per report. */
    static final int MAX_MONTHS = 36;

    public record Report(UUID legalEntityId, LocalDate fromMonth, LocalDate toMonth, LocalDate asOf,
            List<SiLiability.Month> months, BigDecimal payable, BigDecimal paid, BigDecimal outstanding,
            BigDecimal interest, BigDecimal retroInterest, BigDecimal employeeArrears, List<String> notes) {
    }

    public record PaymentRequest(UUID legalEntityId, LocalDate contributionMonth, LocalDate paidOn, BigDecimal amount,
            String reference, String note) {
    }

    public record CancelRequest(String reason, Integer version) {
    }

    public record DebtRequest(UUID employmentId, LocalDate originMonth, BigDecimal owedAmount, UUID sourceRunId,
            String note) {
    }

    public record RecoverRequest(BigDecimal amount, LocalDate recoveredOn, UUID runId, String note, Integer version) {
    }

    public record WaiveRequest(String reason, Integer version) {
    }

    public record DebtView(UUID id, UUID legalEntityId, UUID employmentId, String employeeNo, String fullName,
            LocalDate originMonth, BigDecimal owed, BigDecimal recovered, BigDecimal remaining, String status,
            String source, UUID sourceRunId, String note, List<SiDebtStore.Recovery> recoveries, int version) {
    }

    private final SiDebtStore store;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final BusinessClock clock;
    private final PayAccess access;

    SiDebtService(SiDebtStore store, ProjectionStore projections, AuthorizationService authz,
            ObjectProvider<LegalParameters> legal, BusinessClock clock, PayAccess access) {
        this.store = store;
        this.projections = projections;
        this.authz = authz;
        this.legal = legal;
        this.clock = clock;
        this.access = access;
    }

    // ------------------------------------------------------------------------------------------------ report

    @PayTransactional(readOnly = true)
    public Report report(UUID legalEntityId, LocalDate fromMonth, LocalDate toMonth, LocalDate asOf) {
        scope(legalEntityId, PayrollPermissions.SI_DEBT_VIEW);
        if (fromMonth == null || toMonth == null) {
            throw ApiException.unprocessable("si-debt-months-required", "The months are required");
        }
        LocalDate from = fromMonth.withDayOfMonth(1);
        LocalDate to = toMonth.withDayOfMonth(1);
        if (to.isBefore(from) || from.plusMonths(MAX_MONTHS).isBefore(to.plusMonths(1))) {
            throw ApiException.unprocessable("si-debt-months-invalid",
                    "The months run forwards, at most " + MAX_MONTHS + " of them");
        }
        LocalDate day = asOf == null ? clock.today() : asOf;
        List<String> notes = new ArrayList<>();
        BigDecimal rate = value(legalEntityId, SiRetroService.RATE_KEY, day).map(v -> new BigDecimal(v.toString()))
                .orElse(null);
        if (rate == null) {
            notes.add("legal-parameter-missing: " + SiRetroService.RATE_KEY);
        }
        int due = value(legalEntityId, SiRetroService.DUE_KEY, day).map(v -> new BigDecimal(v.toString()).intValue())
                .orElse(1);
        Map<LocalDate, SiDebtStore.Totals> payable = store.payable(legalEntityId, from, to);
        Map<LocalDate, BigDecimal> paid = store.paid(legalEntityId, from, to);
        Map<LocalDate, BigDecimal> retro = store.retroInterest(legalEntityId, from, to);
        Map<LocalDate, BigDecimal> arrears = store.arrears(legalEntityId, from, to);
        List<SiLiability.Month> months = new ArrayList<>();
        BigDecimal tPayable = BigDecimal.ZERO;
        BigDecimal tPaid = BigDecimal.ZERO;
        BigDecimal tOut = BigDecimal.ZERO;
        BigDecimal tInterest = BigDecimal.ZERO;
        BigDecimal tRetro = BigDecimal.ZERO;
        BigDecimal tArrears = BigDecimal.ZERO;
        for (LocalDate m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            SiDebtStore.Totals t = payable.get(m);
            SiLiability.Month row = SiLiability.of(m, t == null ? null : t.employee(), t == null ? null : t.employer(),
                    paid.get(m), rate, due, day, retro.get(m), arrears.get(m));
            months.add(row);
            tPayable = tPayable.add(row.payable());
            tPaid = tPaid.add(row.paid());
            tOut = tOut.add(row.outstanding());
            tInterest = tInterest.add(row.interest() == null ? BigDecimal.ZERO : row.interest());
            tRetro = tRetro.add(row.retroInterest());
            tArrears = tArrears.add(row.employeeArrears());
        }
        return new Report(legalEntityId, from, to, day, months, tPayable, tPaid, tOut, tInterest, tRetro, tArrears,
                notes);
    }

    // ------------------------------------------------------------------------------------------------ payments

    @PayTransactional(readOnly = true)
    public List<Payment> payments(UUID legalEntityId, LocalDate fromMonth, LocalDate toMonth) {
        scope(legalEntityId, PayrollPermissions.SI_DEBT_VIEW);
        return store.payments(legalEntityId, fromMonth.withDayOfMonth(1), toMonth.withDayOfMonth(1));
    }

    @PayTransactional
    public Payment recordPayment(PaymentRequest r) {
        if (r == null || r.legalEntityId() == null || r.contributionMonth() == null || r.amount() == null) {
            throw ApiException.unprocessable("si-payment-input-required",
                    "The legal entity, the contribution month and the amount are required");
        }
        scope(r.legalEntityId(), PayrollPermissions.SI_DEBT_UPDATE);
        if (r.amount().signum() <= 0) {
            throw ApiException.unprocessable("invalid-amount", "The amount is more than 0");
        }
        UUID id = store.insertPayment(r.legalEntityId(), r.contributionMonth(),
                r.paidOn() == null ? clock.today() : r.paidOn(), r.amount(), blank(r.reference()), blank(r.note()));
        return store.payment(id, false).orElseThrow();
    }

    @PayTransactional
    public Payment cancelPayment(UUID id, CancelRequest r) {
        Payment p = store.payment(id, true).orElseThrow(() -> ApiException.notFound("SI payment", id));
        scope(p.legalEntityId(), PayrollPermissions.SI_DEBT_UPDATE);
        version(r == null ? null : r.version(), p.version());
        String reason = blank(r.reason());
        if (reason == null) {
            throw ApiException.unprocessable("si-payment-reason-required", "Give the reason of the cancellation");
        }
        if (!"ACTIVE".equals(p.status())) {
            throw ApiException.conflict("si-payment-cancelled", "The payment is already cancelled");
        }
        store.cancelPayment(id, reason);
        return store.payment(id, false).orElseThrow();
    }

    // ------------------------------------------------------------------------------------------------ employees

    @PayTransactional(readOnly = true)
    public List<DebtView> debts(UUID legalEntityId, UUID employmentId, String status) {
        scope(legalEntityId, PayrollPermissions.SI_DEBT_VIEW);
        return store.debts(legalEntityId, employmentId, status == null ? null : status.toUpperCase(Locale.ROOT))
                .stream().filter(this::visible).map(d -> view(d, false)).toList();
    }

    @PayTransactional
    public DebtView recordDebt(DebtRequest r) {
        if (r == null || r.employmentId() == null || r.originMonth() == null || r.owedAmount() == null) {
            throw ApiException.unprocessable("si-debt-input-required",
                    "The employment, the month and the amount owed are required");
        }
        var p = projections.profile(r.employmentId())
                .orElseThrow(() -> ApiException.notFound("employment", r.employmentId()));
        scope(p.legalEntityId(), PayrollPermissions.SI_DEBT_UPDATE);
        if (!access.employmentVisible(r.employmentId(), PayAccess.Window.month(r.originMonth()))) {
            throw ApiException.notFound("employment", r.employmentId());
        }
        if (r.owedAmount().signum() <= 0) {
            throw ApiException.unprocessable("invalid-amount", "The amount is more than 0");
        }
        UUID id = store.insertDebt(p.legalEntityId(), r.employmentId(), p.personId(), r.originMonth(), r.owedAmount(),
                r.sourceRunId() == null ? "MANUAL" : "RUN", r.sourceRunId(), blank(r.note()));
        return view(store.debt(id, false).orElseThrow(), true);
    }

    @PayTransactional
    public DebtView recover(UUID id, RecoverRequest r) {
        EmployeeDebt d = editable(id, r == null ? null : r.version());
        if (r.amount() == null || r.amount().signum() <= 0) {
            throw ApiException.unprocessable("invalid-amount", "The amount is more than 0");
        }
        BigDecimal remaining = d.owed().subtract(d.recovered());
        if (r.amount().compareTo(remaining) > 0) {
            throw ApiException.unprocessable("si-debt-over-recovery", "At most " + remaining.toPlainString()
                    + " is left to recover");
        }
        store.recover(id, r.amount(), r.recoveredOn() == null ? clock.today() : r.recoveredOn(), r.runId(),
                blank(r.note()));
        return view(store.debt(id, false).orElseThrow(), true);
    }

    @PayTransactional
    public DebtView waive(UUID id, WaiveRequest r) {
        EmployeeDebt d = editable(id, r == null ? null : r.version());
        String reason = blank(r.reason());
        if (reason == null) {
            throw ApiException.unprocessable("si-debt-reason-required", "Give the reason of the waiver");
        }
        store.waive(d.id(), reason);
        return view(store.debt(id, false).orElseThrow(), true);
    }

    /**
     * The open arrears of an employment, oldest first. Decision PAY-P2C-01: later runs recover them automatically
     * ({@link SiArrearsRecovery}, STATUTORY after SI and PIT, setting {@code pay.si_arrears.auto_recover}); by hand
     * ({@link #recover}) or waived when the legal entity switched that off.
     */
    @PayTransactional(readOnly = true)
    public List<EmployeeDebt> openArrears(UUID employmentId) {
        return store.debts(null, employmentId, "OPEN");
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private EmployeeDebt editable(UUID id, Integer version) {
        EmployeeDebt d = store.debt(id, true).orElseThrow(() -> ApiException.notFound("SI arrear", id));
        scope(d.legalEntityId(), PayrollPermissions.SI_DEBT_UPDATE);
        if (!visible(d)) {
            throw ApiException.notFound("SI arrear", id);
        }
        version(version, d.version());
        if (!"OPEN".equals(d.status())) {
            throw ApiException.conflict("si-debt-closed", "The arrear is already " + d.status());
        }
        return d;
    }

    private static void version(Integer given, int current) {
        if (given == null || given != current) {
            throw ApiException.conflict("stale-version", "The record was changed; reload it");
        }
    }

    private boolean visible(EmployeeDebt d) {
        return access.employmentVisible(d.employmentId(), PayAccess.Window.month(d.originMonth()));
    }

    private DebtView view(EmployeeDebt d, boolean withRecoveries) {
        var p = projections.profile(d.employmentId()).orElse(null);
        return new DebtView(d.id(), d.legalEntityId(), d.employmentId(), p == null ? null : p.employeeNo(),
                p == null ? null : p.fullName(), d.originMonth(), d.owed(), d.recovered(),
                d.owed().subtract(d.recovered()), d.status(), d.source(), d.sourceRunId(), d.note(),
                withRecoveries ? store.recoveries(d.id()) : List.of(), d.version());
    }

    private Optional<Object> value(UUID le, String key, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        return lp == null ? Optional.empty()
                : lp.value(key, new LegalParameters.Scope(le, null), asOf).map(LegalParameters.Value::value);
    }

    private void scope(UUID legalEntityId, String permission) {
        if (legalEntityId == null || !authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}

package vn.yourhrm.payroll.internal.application.loan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.opening.OpeningBalanceGate;
import vn.yourhrm.payroll.internal.domain.loan.Instalments;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Loan;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Opening balance of loans and advances not yet recovered at go-live ({@code OB_LOAN}, ADR-0037, US-PAY-105): per
 * employee and loan number the principal, the outstanding balance, the instalment amount and the next deduction month
 * (from the go-live month on). The loan becomes ACTIVE with {@code source = OPENING} (already approved and disbursed
 * in the former system: no workflow) and a plan of the outstanding balance in instalments from the next deduction
 * month, plus an OPENING ledger movement. A re-load of the same loan is a no-op; a loan number already used otherwise
 * is an error. Locked once a REGULAR run of the legal entity is approved; rolled back until the first run is
 * calculated. Reconciliation: Σ outstanding ({@code LOAN_OUTSTANDING}).
 */
@Component
class LoanOpeningImport implements ImportType {

    static final String CODE = "OB_LOAN";
    static final String CHECK = "LOAN_OUTSTANDING";

    private final LoanStore store;
    private final LoanService loans;
    private final SiLedgerStore runs;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final PayAccess access;
    private final OpeningBalanceGate gate;
    private final TransactionTemplate rowTx;

    LoanOpeningImport(LoanStore store, LoanService loans, SiLedgerStore runs, ProjectionStore projections,
            AuthorizationService authz, PayAccess access, OpeningBalanceGate gate,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.access = access;
        this.store = store;
        this.loans = loans;
        this.runs = runs;
        this.projections = projections;
        this.authz = authz;
        this.gate = gate;
        this.rowTx = new TransactionTemplate(payTm);
        this.rowTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "pay", "Dư nợ vay / tạm ứng đầu kỳ", "Loans and advances (opening)", "1",
                PayrollPermissions.LOAN_UPDATE, List.of(
                        Column.of("employee_no", "Mã nhân viên", "Employee number", ColumnType.TEXT, true),
                        Column.of("loan_no", "Số khoản vay", "Loan number", ColumnType.TEXT, true),
                        Column.of("loan_type", "Loại (LOAN, SALARY_ADVANCE, CASH_ADVANCE)",
                                "Type (LOAN, SALARY_ADVANCE, CASH_ADVANCE)", ColumnType.TEXT, false),
                        new Column("principal_amount", "Số tiền gốc", "Principal", ColumnType.DECIMAL, true, null,
                                true, null, null),
                        new Column("outstanding_amount", "Dư nợ tại ngày go-live", "Outstanding at go-live",
                                ColumnType.DECIMAL, true, null, true, null, null),
                        new Column("installment_amount", "Số tiền mỗi kỳ trả", "Instalment", ColumnType.DECIMAL,
                                true, null, true, null, null),
                        Column.of("next_deduction_month", "Tháng khấu trừ tiếp theo", "Next deduction month",
                                ColumnType.DATE, true),
                        Column.of("disbursed_date", "Ngày giải ngân", "Disbursed on", ColumnType.DATE, false),
                        Column.of("component_code", "Mã thành phần khấu trừ", "Deduction component code",
                                ColumnType.TEXT, false)),
                List.of("loan_no"), false, true, List.of(),
                List.of(new ControlCheck(CHECK, "Tổng dư nợ vay / tạm ứng", "Total outstanding loans")));
    }

    private record Parsed(UUID employmentId, UUID legalEntityId, String loanNo, String type, BigDecimal principal,
            BigDecimal outstanding, BigDecimal instalment, LocalDate next, LocalDate disbursed, UUID component,
            List<BigDecimal> plan) {
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        try {
            rowTx.executeWithoutResult(s -> {
                s.setRollbackOnly();
                write(ctx, parse(ctx, row));
            });
        } catch (ApiException e) {
            out.add(RowMessage.error(null, e.code(), e.getMessage(), e.getMessage()));
        }
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        return rowTx.execute(s -> write(ctx, parse(ctx, row)));
    }

    @Override
    public List<String> undoBlockers(ImportContext ctx, List<CommittedRow> rows) {
        return rowTx.execute(s -> runs.anyRunCalculated()
                ? List.of("A payroll run was calculated: the opening loans can no longer be rolled back")
                : gate.blocker(ctx.legalEntityId()).map(List::of).orElse(List.of()));
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        rowTx.executeWithoutResult(s -> store.deleteOpening(ctx.jobId()));
    }

    @Override
    public List<ReconciliationValue> stagedTotals(ImportContext ctx, List<ImportRow> rows) {
        BigDecimal sum = rows.stream().map(r -> r.decimal("outstanding_amount")).filter(v -> v != null)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return List.of(new ReconciliationValue(CHECK, "ALL", sum));
    }

    @Override
    public List<ReconciliationValue> committedTotals(ImportContext ctx, List<CommittedRow> rows) {
        // the balance at load = the OPENING ledger movement (later recoveries do not change the reconciliation)
        BigDecimal loaded = rowTx.execute(s -> store.ofImportJob(ctx.jobId()).stream()
                .flatMap(l -> store.transactions(l.id()).stream())
                .filter(t -> "OPENING".equals(t.type())).map(LoanStore.Txn::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        return List.of(new ReconciliationValue(CHECK, "ALL", loaded));
    }

    private Parsed parse(ImportContext ctx, ImportRow row) {
        if (!ctx.openingBalance()) {
            throw ApiException.unprocessable("opening-balance-mode-required", "Loans are loaded in opening-balance"
                    + " mode (go-live) only");
        }
        if (ctx.legalEntityId() == null || ctx.asOfDate() == null) {
            throw ApiException.unprocessable("legal-entity-required", "The import job needs its legal entity and"
                    + " go-live date");
        }
        gate.requireOpen(ctx.legalEntityId());
        String no = row.text("employee_no");
        UUID emp = no == null ? null : projections.employmentByNumber(ctx.legalEntityId(), no).orElse(null);
        var profile = emp == null ? null : projections.profile(emp).orElse(null);
        if (profile == null || !authz.can(PayrollPermissions.LOAN_UPDATE,
                new AuthorizationTarget.LegalEntity(profile.legalEntityId()))
                || !access.employmentVisible(emp, PayAccess.EVER)) {
            throw ApiException.unprocessable("employee-not-found", "Employee " + no + " is not known to Payroll in"
                    + " the job's legal entity");
        }
        if (profile.endDate() != null && profile.endDate().isBefore(ctx.asOfDate())) {
            throw ApiException.unprocessable("employee-terminated", "Employee " + no + " left before go-live");
        }
        String type = row.text("loan_type") == null ? "LOAN" : row.text("loan_type").strip().toUpperCase(Locale.ROOT);
        if (!LoanService.TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-loan-type", "The loan type is one of " + LoanService.TYPES);
        }
        BigDecimal principal = row.decimal("principal_amount");
        BigDecimal outstanding = row.decimal("outstanding_amount");
        BigDecimal instalment = row.decimal("installment_amount");
        if (principal == null || outstanding == null || principal.signum() <= 0 || outstanding.signum() <= 0
                || outstanding.compareTo(principal) > 0 || whole(principal) || whole(outstanding)) {
            throw ApiException.unprocessable("invalid-balance", "The outstanding balance is a whole VND amount above 0"
                    + " and at most the principal");
        }
        LocalDate next = row.date("next_deduction_month");
        if (next == null || next.withDayOfMonth(1).isBefore(ctx.asOfDate().withDayOfMonth(1))) {
            throw ApiException.unprocessable("invalid-next-month", "The next deduction month is the go-live month or"
                    + " later");
        }
        List<BigDecimal> plan;
        try {
            plan = Instalments.byAmount(outstanding, instalment == null || whole(instalment) ? BigDecimal.ZERO
                    : instalment);
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw ApiException.unprocessable("invalid-instalment-plan", "The instalment is a whole VND amount above 0"
                    + " giving at most " + Instalments.MAX_COUNT + " instalments");
        }
        return new Parsed(profile.employmentId(), profile.legalEntityId(), row.text("loan_no").strip(), type,
                principal, outstanding, instalment, next.withDayOfMonth(1), row.date("disbursed_date"),
                loans.component(row.text("component_code")), plan);
    }

    private static boolean whole(BigDecimal v) {
        return v.stripTrailingZeros().scale() > 0;
    }

    private CommitResult write(ImportContext ctx, Parsed p) {
        Loan existing = store.list(p.employmentId(), null, null).stream()
                .filter(l -> l.loanNo().equals(p.loanNo())).findFirst().orElse(null);
        if (existing != null) {
            boolean same = "OPENING".equals(existing.source()) && existing.principal().compareTo(p.principal()) == 0
                    && existing.startMonth().equals(p.next()) && existing.loanType().equals(p.type());
            if (same) {
                return CommitResult.updated("pay.loan", existing.id());
            }
            throw ApiException.unprocessable("opening-exists", "Loan " + p.loanNo() + " is already loaded");
        }
        if (store.loanNoTaken(p.loanNo())) {
            throw ApiException.unprocessable("loan-no-taken", "Loan number " + p.loanNo() + " is already used");
        }
        UUID id = Ids.newId();
        store.insert(new LoanStore.NewLoan(id, p.employmentId(), p.legalEntityId(), p.loanNo(), p.type(),
                p.principal(), p.outstanding(), p.plan().size(), p.instalment(), p.next(), "ACTIVE", p.component(),
                null, "OPENING", ctx.jobId(), p.disbursed()));
        for (int i = 0; i < p.plan().size(); i++) {
            store.insertInstalment(id, i + 1, p.next().plusMonths(i), p.plan().get(i));
        }
        store.insertTxn(id, "OPENING", ctx.asOfDate(), null, p.outstanding(), p.outstanding(), null, ctx.jobId(),
                "[]", null);
        return CommitResult.created("pay.loan", id);
    }
}

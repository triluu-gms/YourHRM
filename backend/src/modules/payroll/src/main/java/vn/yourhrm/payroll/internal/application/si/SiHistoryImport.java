package vn.yourhrm.payroll.internal.application.si;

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
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore.NewRow;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore.Row;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Opening balance of the SI history ({@code OB_SI_HISTORY}, ADR-0037, US-PAY-064): the months contributed before
 * go-live, per employee, month and insurance type, with the basis, rates and amounts as declared to VSS, and the unit
 * code of the employer that contributed (also an earlier one). Opening-balance mode only. The rows become
 * {@code source = OPENING}: trusted, never recalculated, rolled back only until the tenant's first run is calculated.
 * A re-load of the same values is a no-op; different values for a loaded month are an error. Rates are percent in the
 * file. Reconciliation: Σ employee + employer amounts ({@code SI_TOTAL}).
 */
@Component
class SiHistoryImport implements ImportType {

    static final String CODE = "OB_SI_HISTORY";
    static final String CHECK = "SI_TOTAL";

    private final SiLedgerStore store;
    private final SiLedgerService service;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final PayAccess access;
    private final TransactionTemplate rowTx;
    private final OpeningBalanceGate gate;

    SiHistoryImport(SiLedgerStore store, SiLedgerService service, ProjectionStore projections,
            AuthorizationService authz, PayAccess access,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTm,
            OpeningBalanceGate gate) {
        this.access = access;
        this.gate = gate;
        this.store = store;
        this.service = service;
        this.projections = projections;
        this.authz = authz;
        this.rowTx = new TransactionTemplate(payTm);
        this.rowTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "pay", "Lịch sử đóng BHXH đầu kỳ", "SI contribution history (opening)", "1",
                PayrollPermissions.SI_UPDATE, List.of(
                        Column.of("employee_no", "Mã nhân viên", "Employee number", ColumnType.TEXT, true),
                        Column.of("contribution_month", "Tháng đóng (ngày đầu tháng)", "Contribution month (first day)",
                                ColumnType.DATE, true),
                        Column.of("insurance_type", "Loại bảo hiểm (SI, HI, UI, OA_OD, TU)",
                                "Insurance type (SI, HI, UI, OA_OD, TU)", ColumnType.TEXT, true),
                        Column.of("status", "Trạng thái (CONTRIBUTE, EXEMPT, NO_CONTRIBUTION)",
                                "Status (CONTRIBUTE, EXEMPT, NO_CONTRIBUTION)", ColumnType.TEXT, false),
                        Column.of("basis_amount", "Mức lương đóng", "SI salary", ColumnType.DECIMAL, true),
                        Column.of("ee_rate", "Tỷ lệ NLĐ (%)", "Employee rate (%)", ColumnType.DECIMAL, false),
                        Column.of("er_rate", "Tỷ lệ NSDLĐ (%)", "Employer rate (%)", ColumnType.DECIMAL, false),
                        Column.of("ee_amount", "Số tiền NLĐ", "Employee amount", ColumnType.DECIMAL, false),
                        Column.of("er_amount", "Số tiền NSDLĐ", "Employer amount", ColumnType.DECIMAL, false),
                        Column.of("si_unit_code", "Mã đơn vị BHXH", "VSS unit code", ColumnType.TEXT, false),
                        Column.of("exemption_reason_code", "Lý do không đóng", "Reason", ColumnType.TEXT, false)),
                List.of("employee_no", "contribution_month", "insurance_type"), false, true, List.of(),
                List.of(new ControlCheck(CHECK, "Tổng số tiền đóng (NLĐ + NSDLĐ)", "Total contributions (EE + ER)")));
    }

    private record Parsed(UUID employmentId, UUID personId, UUID legalEntityId, LocalDate month, String type,
            String status, BigDecimal basis, BigDecimal eeRate, BigDecimal erRate, BigDecimal ee, BigDecimal er,
            String unit, String reason) {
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
        return rowTx.execute(s -> store.anyRunCalculated()
                ? List.of("A payroll run was calculated: the opening SI history can no longer be rolled back")
                : gate.blocker(ctx.legalEntityId()).map(List::of).orElse(List.of()));
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        rowTx.executeWithoutResult(s -> store.deleteOpening(ctx.jobId()));
    }

    @Override
    public List<ReconciliationValue> stagedTotals(ImportContext ctx, List<ImportRow> rows) {
        BigDecimal sum = BigDecimal.ZERO;
        for (ImportRow r : rows) {
            for (String k : List.of("ee_amount", "er_amount")) {
                BigDecimal v = r.decimal(k);
                if (v != null) {
                    sum = sum.add(v);
                }
            }
        }
        return List.of(new ReconciliationValue(CHECK, "VND", sum));
    }

    @Override
    public List<ReconciliationValue> committedTotals(ImportContext ctx, List<CommittedRow> rows) {
        BigDecimal sum = rowTx.execute(s -> store.ofImportJob(ctx.jobId()).stream()
                .map(r -> r.eeAmount().add(r.erAmount())).reduce(BigDecimal.ZERO, BigDecimal::add));
        return List.of(new ReconciliationValue(CHECK, "VND", sum));
    }

    private Parsed parse(ImportContext ctx, ImportRow row) {
        if (!ctx.openingBalance()) {
            throw ApiException.unprocessable("opening-balance-mode-required", "The SI history is loaded in"
                    + " opening-balance mode (go-live) only");
        }
        if (ctx.legalEntityId() == null) {
            throw ApiException.unprocessable("legal-entity-required", "The import job needs its legal entity");
        }
        gate.requireOpen(ctx.legalEntityId());
        String no = row.text("employee_no");
        UUID emp = no == null ? null : projections.employmentByNumber(ctx.legalEntityId(), no).orElse(null);
        var profile = emp == null ? null : projections.profile(emp).orElse(null);
        if (profile == null || !authz.can(PayrollPermissions.SI_UPDATE,
                new AuthorizationTarget.LegalEntity(profile.legalEntityId()))
                || !access.employmentVisible(emp, PayAccess.EVER)) {
            throw ApiException.unprocessable("employee-not-found", "Employee " + no + " is not known to Payroll in"
                    + " the job's legal entity");
        }
        LocalDate month = row.date("contribution_month");
        if (month == null || (ctx.asOfDate() != null && !month.isBefore(ctx.asOfDate().withDayOfMonth(1)))) {
            throw ApiException.unprocessable("month-not-before-go-live", "The month must be before the go-live month");
        }
        String type = upper(row.text("insurance_type"));
        if (!SiLedgerService.TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-insurance-type", "The insurance type is one of "
                    + SiLedgerService.TYPES);
        }
        String status = row.text("status") == null ? "CONTRIBUTE" : upper(row.text("status"));
        if (!SiLedgerService.STATUSES.contains(status)) {
            throw ApiException.unprocessable("invalid-status", "The status is one of " + SiLedgerService.STATUSES);
        }
        BigDecimal basis = row.decimal("basis_amount");
        BigDecimal ee = zero(row.decimal("ee_amount"));
        BigDecimal er = zero(row.decimal("er_amount"));
        if (basis == null || basis.signum() < 0 || ee.signum() < 0 || er.signum() < 0
                || !"CONTRIBUTE".equals(status) && (ee.signum() != 0 || er.signum() != 0)) {
            throw ApiException.unprocessable("invalid-amount", "Amounts are 0 or more, and 0 when nothing was"
                    + " contributed");
        }
        return new Parsed(profile.employmentId(), profile.personId(), profile.legalEntityId(), month.withDayOfMonth(1),
                type, status, basis, SiLedgerService.fraction(row.decimal("ee_rate")),
                SiLedgerService.fraction(row.decimal("er_rate")), ee, er, row.text("si_unit_code"),
                row.text("exemption_reason_code"));
    }

    private CommitResult write(ImportContext ctx, Parsed p) {
        Row current = store.current(p.employmentId(), p.month(), p.type()).orElse(null);
        if (current != null) {
            boolean same = "OPENING".equals(current.source()) && current.status().equals(p.status())
                    && current.basisAmount().compareTo(p.basis()) == 0 && current.eeAmount().compareTo(p.ee()) == 0
                    && current.erAmount().compareTo(p.er()) == 0;
            if (same) {
                return CommitResult.updated("pay.si_contribution", current.id());
            }
            throw ApiException.unprocessable("opening-exists", "The month " + p.month() + " of type " + p.type()
                    + " is already in the SI history");
        }
        UUID id = store.insert(new NewRow(p.employmentId(), p.personId(), p.legalEntityId(), p.unit(), p.month(),
                p.type(), "OPENING", p.status(), p.reason(), p.basis(), null, p.eeRate(), p.erRate(), p.ee(), p.er(),
                "SINGLE", null, null, null, ctx.jobId(), null));
        service.posted(p.legalEntityId(), p.personId(), p.employmentId(), p.month(), "OPENING", null);
        return CommitResult.created("pay.si_contribution", id);
    }

    private static String upper(String s) {
        return s == null ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static BigDecimal zero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}

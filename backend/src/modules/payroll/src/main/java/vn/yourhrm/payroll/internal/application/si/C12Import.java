package vn.yourhrm.payroll.internal.application.si;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.si.C12ReconciliationService.NoticeRow;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Import of the VSS notice C12-TS of a month through Core's import engine (BR-PAY-047, US-PAY-067;
 * {@code PAY_C12_TS}): the amounts due per fund (SI, HI, UI, OA_OD), and per employee when the notice lists them. The
 * job's legal entity is the employer. Each committed row is added to the month's notice and the reconciliation is
 * refreshed ({@link C12ReconciliationService}); a new job replaces the previous notice.
 */
@Component
class C12Import implements ImportType {

    static final String CODE = "PAY_C12_TS";

    private final C12ReconciliationService service;
    private final TransactionTemplate rowTx;

    C12Import(C12ReconciliationService service, @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.service = service;
        this.rowTx = new TransactionTemplate(payTm);
        this.rowTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "pay", "Thông báo kết quả đóng BHXH (C12-TS)", "VSS contribution notice (C12-TS)",
                "1", PayrollPermissions.SI_DECLARATION, List.of(
                        Column.of("contribution_month", "Tháng (ngày đầu tháng)", "Month (first day)", ColumnType.DATE,
                                true),
                        Column.of("fund_code", "Quỹ (SI, HI, UI, OA_OD)", "Fund (SI, HI, UI, OA_OD)", ColumnType.TEXT,
                                true),
                        Column.of("employee_no", "Mã nhân viên (nếu có)", "Employee number (optional)",
                                ColumnType.TEXT, false),
                        Column.of("amount", "Số phải đóng", "Amount due", ColumnType.DECIMAL, true)),
                List.of("contribution_month", "fund_code", "employee_no"), true, false, List.of(), List.of());
    }

    private record Parsed(LocalDate month, NoticeRow row) {
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        try {
            rowTx.executeWithoutResult(s -> {
                s.setRollbackOnly();
                Parsed p = parse(ctx, row);
                service.addNoticeRow(ctx.legalEntityId(), p.month(), ctx.jobId(), p.row());
            });
        } catch (ApiException e) {
            out.add(RowMessage.error(null, e.code(), e.getMessage(), e.getMessage()));
        }
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        rowTx.executeWithoutResult(s -> {
            Parsed p = parse(ctx, row);
            service.addNoticeRow(ctx.legalEntityId(), p.month(), ctx.jobId(), p.row());
        });
        return CommitResult.created("pay.si_declaration", ctx.jobId());
    }

    private static Parsed parse(ImportContext ctx, ImportRow row) {
        if (ctx.legalEntityId() == null) {
            throw ApiException.unprocessable("legal-entity-required", "The import job needs its legal entity");
        }
        LocalDate month = row.date("contribution_month");
        String fund = row.text("fund_code") == null ? null : row.text("fund_code").strip().toUpperCase(Locale.ROOT);
        BigDecimal amount = row.decimal("amount");
        if (month == null || fund == null || !C12ReconciliationService.FUNDS.contains(fund)) {
            throw ApiException.unprocessable("invalid-fund", "The month and a fund among "
                    + C12ReconciliationService.FUNDS + " are required");
        }
        if (amount == null || amount.signum() < 0) {
            throw ApiException.unprocessable("invalid-amount", "The amount is 0 or more");
        }
        return new Parsed(month.withDayOfMonth(1), new NoticeRow(fund, row.text("employee_no"), amount));
    }
}

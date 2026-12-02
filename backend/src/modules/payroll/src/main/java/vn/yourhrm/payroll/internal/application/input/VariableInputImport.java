package vn.yourhrm.payroll.internal.application.input;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.RowInput;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.Valid;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.PeriodRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Excel / CSV import of variable inputs through Core's import engine (BR-PAY-029, US-PAY-052;
 * {@code PAY_VARIABLE_INPUT}): one row per employee, component and amount (or quantity x rate) of a pay group's
 * period, checked like a grid entry ({@link VariableInputService}). The rows of one job and period form one IMPORT
 * batch, rolled back by the job's rollback while no approved run used them.
 *
 * <p>Core calls {@code validate} / {@code commit} in its own transaction; Payroll's writes cannot join it
 * (ADR-0021). Each row is written in its own Payroll transaction; validation runs the same path in a Payroll
 * transaction that is always rolled back.
 */
@Component
class VariableInputImport implements ImportType {

    private static final Logger log = LoggerFactory.getLogger(VariableInputImport.class);
    static final String CODE = "PAY_VARIABLE_INPUT";

    private final VariableInputService service;
    private final TransactionTemplate rowTx;

    VariableInputImport(VariableInputService service, @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.service = service;
        this.rowTx = new TransactionTemplate(payTm);
        this.rowTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "pay", "Dữ liệu biến đổi của kỳ lương", "Variable pay inputs", "1",
                PayrollPermissions.INPUT_UPDATE, List.of(
                        Column.of("employee_no", "Mã nhân viên", "Employee number", ColumnType.TEXT, true),
                        Column.of("pay_group_code", "Mã nhóm trả lương", "Pay group code", ColumnType.TEXT, true),
                        Column.of("period_month", "Tháng lương (ngày đầu tháng)", "Pay month (first day)",
                                ColumnType.DATE, true),
                        Column.of("component_code", "Mã thành phần lương", "Pay component code", ColumnType.TEXT,
                                true),
                        Column.of("amount", "Số tiền", "Amount", ColumnType.DECIMAL, false),
                        Column.of("qty", "Số lượng", "Quantity", ColumnType.DECIMAL, false),
                        Column.of("rate", "Đơn giá", "Rate", ColumnType.DECIMAL, false),
                        Column.of("effective_date", "Ngày phát sinh", "Date in the period", ColumnType.DATE,
                                false)),
                List.of("employee_no", "pay_group_code", "period_month", "component_code", "effective_date"), false,
                false, List.of(), List.of());
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        try {
            rowTx.executeWithoutResult(s -> {
                s.setRollbackOnly();
                Placed p = place(row);
                service.validateForImport(p.period().id(), p.row());
            });
        } catch (RuntimeException ex) {
            out.add(error(ex));
        }
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        UUID id = rowTx.execute(s -> {
            Placed p = place(row);
            Valid v = service.validateForImport(p.period().id(), p.row());
            return service.insertImported(p.period().id(), ctx.jobId(), v);
        });
        return CommitResult.created("pay.variable_input", id);
    }

    @Override
    public List<String> undoBlockers(ImportContext ctx, List<CommittedRow> rows) {
        return rowTx.execute(s -> service.undoBlockers(ctx.jobId()));
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        rowTx.executeWithoutResult(s -> service.undoImport(ctx.jobId()));
    }

    private record Placed(PeriodRow period, RowInput row) {
    }

    private Placed place(ImportRow row) {
        String group = row.text("pay_group_code");
        LocalDate month = row.date("period_month");
        if (group == null || month == null) {
            throw ApiException.unprocessable("period-required", "The pay group code and the pay month are required");
        }
        PeriodRow period = service.periodOf(group.strip(), month).orElseThrow(() -> ApiException.unprocessable(
                "period-not-found", "Pay group " + group + " has no period for " + month.withDayOfMonth(1)));
        BigDecimal amount = row.decimal("amount");
        BigDecimal qty = row.decimal("qty");
        return new Placed(period, new RowInput(null, row.text("employee_no"), row.text("component_code"), qty,
                row.decimal("rate"), amount, row.date("effective_date"), "REGULAR", "IMPORT"));
    }

    private static RowMessage error(RuntimeException ex) {
        if (ex instanceof ApiException a) {
            return RowMessage.error(null, a.code(), a.getMessage(), a.getMessage());
        }
        log.warn("Payroll input import row failed unexpectedly: {}", ex.getClass().getSimpleName());
        return RowMessage.error(null, "unexpected-error", "Lỗi không xác định: " + ex.getClass().getSimpleName(),
                "Unexpected error: " + ex.getClass().getSimpleName());
    }
}

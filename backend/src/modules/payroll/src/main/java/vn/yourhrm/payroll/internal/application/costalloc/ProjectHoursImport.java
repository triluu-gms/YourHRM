package vn.yourhrm.payroll.internal.application.costalloc;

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
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.costalloc.CostAllocStore;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Excel / CSV import of project hours through Core's import engine (BR-PAY-114, decision PAY-P2-07;
 * {@code PAY_PROJECT_HOURS}): one row per employee, month and ERP project code, the hours of the month, for the
 * PROJECT_TIME cost allocation. The same row replaces earlier hours of that employee x month x project (UPDATED);
 * rows are written with source IMPORT. Rollback removes the rows the job created.
 * Decision PAY-P2C-11: manual / imported hours stay the source in Phase 2; a T&amp;A source (IF-PAY-C-26) is Phase 3
 * (backlog {@code ATT-BL-PROJECT-TIME}).
 *
 * <p>Core calls {@code validate} / {@code commit} in its own transaction; Payroll's writes cannot join it
 * (ADR-0021): each row is written in its own Payroll transaction, validation runs the same path in one that is always
 * rolled back.
 */
@Component
class ProjectHoursImport implements ImportType {

    private static final Logger log = LoggerFactory.getLogger(ProjectHoursImport.class);
    static final String CODE = "PAY_PROJECT_HOURS";
    static final String ENTITY = "pay.cost_allocation_hours";

    private final CostAllocationService service;
    private final TransactionTemplate rowTx;

    ProjectHoursImport(CostAllocationService service, @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.service = service;
        this.rowTx = new TransactionTemplate(payTm);
        this.rowTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "pay", "Giờ làm theo dự án (phân bổ chi phí)", "Project hours (cost allocation)",
                "1", PayrollPermissions.COSTALLOC_UPDATE, List.of(
                        Column.lookup("legal_entity", "Pháp nhân", "Legal entity", "LEGAL_ENTITY", false),
                        Column.of("employee_no", "Mã nhân viên", "Employee number", ColumnType.TEXT, true),
                        Column.of("period_month", "Tháng (ngày đầu tháng)", "Month (first day)", ColumnType.DATE,
                                true),
                        Column.of("project_code", "Mã dự án (theo ERP)", "Project code (as in the ERP)",
                                ColumnType.TEXT, true),
                        Column.of("hours", "Số giờ", "Hours", ColumnType.DECIMAL, true)),
                List.of("legal_entity", "employee_no", "period_month", "project_code"), false, false, List.of(),
                List.of());
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        try {
            rowTx.executeWithoutResult(s -> {
                s.setRollbackOnly();
                write(ctx, row, false);
            });
        } catch (RuntimeException ex) {
            out.add(error(ex));
        }
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        CostAllocStore.Upserted u = rowTx.execute(s -> write(ctx, row, true));
        return u.created() ? CommitResult.created(ENTITY, u.id()) : CommitResult.updated(ENTITY, u.id());
    }

    @Override
    public List<String> undoBlockers(ImportContext ctx, List<CommittedRow> rows) {
        return List.of();
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        List<UUID> created = rows.stream().filter(r -> "CREATED".equals(r.action()) && r.targetId() != null)
                .map(CommittedRow::targetId).toList();
        rowTx.executeWithoutResult(s -> service.undoImportedHours(created));
    }

    private CostAllocStore.Upserted write(ImportContext ctx, ImportRow row, boolean write) {
        UUID le = row.id("legal_entity") != null ? row.id("legal_entity") : ctx.legalEntityId();
        return service.importHours(le, row.text("employee_no"), row.date("period_month"), row.text("project_code"),
                row.decimal("hours"), write);
    }

    private static RowMessage error(RuntimeException ex) {
        if (ex instanceof ApiException a) {
            return RowMessage.error(null, a.code(), a.getMessage(), a.getMessage());
        }
        log.warn("Payroll project hours import row failed unexpectedly: {}", ex.getClass().getSimpleName());
        return RowMessage.error(null, "unexpected-error", "Lỗi không xác định: " + ex.getClass().getSimpleName(),
                "Unexpected error: " + ex.getClass().getSimpleName());
    }
}

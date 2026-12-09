package vn.yourhrm.payroll.internal.application.opening;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.opening.LegacyPayrollStore;

/**
 * The customer's legacy final payroll for the optional one-month comparison ({@code PAY_LEGACY_PAYROLL}, BR-SAAS-073,
 * US-SAAS-069): one row per employee × legacy pay item of one month, in the job's legal entity. Each legacy item code is
 * mapped to a Payroll element through the setting {@code pay.comparison_element_map}; an unmapped item is a warning
 * (it shows as UNMAPPED in SaaS's variance report). Stored in {@code pay.legacy_payroll_line} (evidence only, never
 * paid); re-importing the same employee × item × month replaces the amount; a job can be rolled back.
 */
@Component
class LegacyPayrollImport implements ImportType {

    static final String CODE = "PAY_LEGACY_PAYROLL";

    private final LegacyPayrollStore store;
    private final ProjectionStore projections;
    private final ComparisonElementService elements;
    private final TransactionTemplate rowTx;

    LegacyPayrollImport(LegacyPayrollStore store, ProjectionStore projections, ComparisonElementService elements,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.store = store;
        this.projections = projections;
        this.elements = elements;
        this.rowTx = new TransactionTemplate(payTm);
        this.rowTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "pay", "Bảng lương cuối cùng của hệ thống cũ", "Legacy final payroll", "1",
                PayrollPermissions.OPENING_LOAD, List.of(
                        Column.of("employee_no", "Mã nhân viên", "Employee number", ColumnType.TEXT, true),
                        Column.of("period_month", "Tháng lương (ngày đầu tháng)", "Pay month (first day)",
                                ColumnType.DATE, true),
                        new Column("item_code", "Mã khoản lương (hệ thống cũ)", "Legacy pay item code",
                                ColumnType.TEXT, true, null, false,
                                "Mã cột trên bảng lương cũ; ánh xạ sang phần tử YourHRM trong cài đặt"
                                        + " pay.comparison_element_map",
                                "Column code of the legacy payroll; mapped in setting pay.comparison_element_map"),
                        Column.of("item_name", "Tên khoản lương", "Pay item name", ColumnType.TEXT, false),
                        new Column("amount", "Số tiền", "Amount", ColumnType.DECIMAL, true, null, true, null, null)),
                List.of("employee_no", "period_month", "item_code"), false, false, List.of(), List.of());
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        if (ctx.legalEntityId() == null) {
            out.add(RowMessage.error(null, "legal-entity-required", "Lần import cần chọn pháp nhân",
                    "The import job needs its legal entity"));
            return out;
        }
        LocalDate month = row.date("period_month");
        if (month.getDayOfMonth() != 1) {
            out.add(RowMessage.error("period_month", "invalid-month", "Tháng lương là ngày đầu tháng",
                    "The pay month is the first day of a month"));
        }
        if (rowTx.execute(s -> projections.employmentByNumber(ctx.legalEntityId(), row.text("employee_no")))
                .isEmpty()) {
            out.add(RowMessage.error("employee_no", "employee-not-found", "Không tìm thấy nhân viên "
                    + row.text("employee_no") + " trong pháp nhân", "Employee " + row.text("employee_no")
                    + " is not known in the legal entity"));
        }
        if (element(ctx, row) == null) {
            out.add(RowMessage.warning("item_code", "item-not-mapped", "Khoản " + row.text("item_code")
                    + " chưa được ánh xạ sang phần tử YourHRM", "Item " + row.text("item_code")
                    + " is not mapped to a YourHRM element"));
        }
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        return rowTx.execute(s -> {
            UUID emp = projections.employmentByNumber(ctx.legalEntityId(), row.text("employee_no")).orElseThrow();
            LocalDate month = row.date("period_month");
            String no = row.text("employee_no").strip();
            String code = row.text("item_code").strip();
            boolean created = store.upsertLegacy(ctx.legalEntityId(), month, emp, no, code, row.text("item_name"),
                    element(ctx, row), row.decimal("amount"), ctx.jobId());
            UUID id = store.legacyId(ctx.legalEntityId(), month, no, code);
            return created ? CommitResult.created("pay.legacy_payroll_line", id)
                    : CommitResult.updated("pay.legacy_payroll_line", id);
        });
    }

    @Override
    public List<String> undoBlockers(ImportContext ctx, List<CommittedRow> rows) {
        return List.of();
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        rowTx.executeWithoutResult(s -> store.deleteLegacy(rows.stream()
                .filter(r -> "CREATED".equals(r.action())).map(CommittedRow::targetId).toList()));
    }

    private String element(ImportContext ctx, ImportRow row) {
        Map<String, String> map = elements.mapping(ctx.legalEntityId());
        String code = row.text("item_code");
        return code == null ? null : map.get(code.strip());
    }
}

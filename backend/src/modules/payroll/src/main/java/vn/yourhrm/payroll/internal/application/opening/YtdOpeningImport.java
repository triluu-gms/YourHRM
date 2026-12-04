package vn.yourhrm.payroll.internal.application.opening;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.opening.OpeningStore;
import vn.yourhrm.payroll.internal.infra.opening.OpeningStore.Ytd;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Opening balance of the payroll year to date ({@code OB_YTD_PAYROLL}, ADR-0037, US-PAY-103, BR-PAY-122): one row per
 * employee and month of the current tax year before go-live, with the monthly totals the customer's last payroll
 * paid (gross, taxable, exempt, employee and employer insurance, union dues, family deduction, other PIT
 * deductions, assessable income, PIT withheld, net). Opening-balance mode only; the rows become
 * {@code pay.ytd_balance} with {@code source = OPENING}: trusted, never recalculated, read by the month-cumulative
 * PIT, the 05/QTT finalisation and the certificates (US-PAY-107). A re-load of the same values is a no-op; different
 * values for a loaded month are an error. An employee SI amount that differs from the loaded SI history of the month
 * is a warning (cross-template check, DESIGN §13.4). Locked once a REGULAR run of the legal entity is approved.
 * Reconciliation per month ({@code yyyy-MM} grain): YTD_GROSS, YTD_TAXABLE, YTD_PIT, YTD_NET.
 */
@Component
class YtdOpeningImport implements ImportType {

    static final String CODE = "OB_YTD_PAYROLL";

    /** Template column → balance code. */
    static final Map<String, String> COLUMNS = new LinkedHashMap<>();

    static {
        COLUMNS.put("gross", "GROSS");
        COLUMNS.put("taxable", "TAXABLE");
        COLUMNS.put("exempt", "EXEMPT");
        COLUMNS.put("si_ee", "SI_EE");
        COLUMNS.put("hi_ee", "HI_EE");
        COLUMNS.put("ui_ee", "UI_EE");
        COLUMNS.put("si_er", "SI_ER");
        COLUMNS.put("hi_er", "HI_ER");
        COLUMNS.put("ui_er", "UI_ER");
        COLUMNS.put("oa_od_er", "OA_OD_ER");
        COLUMNS.put("tu_ee", "TU_EE");
        COLUMNS.put("tu_er", "TU_ER");
        COLUMNS.put("family_deduction", "FAMILY_DEDUCTION");
        COLUMNS.put("other_deduction", "OTHER_DEDUCTION");
        COLUMNS.put("assessable", "ASSESSABLE");
        COLUMNS.put("pit_withheld", "PIT_WITHHELD");
        COLUMNS.put("net", "NET");
    }

    /** Reconciliation check → balance code. */
    static final Map<String, String> CHECKS = Map.of("YTD_GROSS", "GROSS", "YTD_TAXABLE", "TAXABLE", "YTD_PIT",
            "PIT_WITHHELD", "YTD_NET", "NET");

    private final OpeningStore store;
    private final SiLedgerStore si;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final PayAccess access;
    private final OpeningBalanceGate gate;
    private final TransactionTemplate rowTx;

    YtdOpeningImport(OpeningStore store, SiLedgerStore si, ProjectionStore projections, AuthorizationService authz,
            PayAccess access, OpeningBalanceGate gate, @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.access = access;
        this.store = store;
        this.si = si;
        this.projections = projections;
        this.authz = authz;
        this.gate = gate;
        this.rowTx = new TransactionTemplate(payTm);
        this.rowTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Definition definition() {
        List<Column> cols = new ArrayList<>();
        cols.add(Column.of("employee_no", "Mã nhân viên", "Employee number", ColumnType.TEXT, true));
        cols.add(Column.of("balance_month", "Tháng (ngày đầu tháng)", "Month (first day)", ColumnType.DATE, true));
        cols.add(money("gross", "Tổng thu nhập", "Gross pay", false));
        cols.add(money("taxable", "Thu nhập chịu thuế", "Taxable income", true));
        cols.add(money("exempt", "Thu nhập miễn thuế", "Exempt income", false));
        cols.add(money("si_ee", "BHXH NLĐ", "SI employee", false));
        cols.add(money("hi_ee", "BHYT NLĐ", "HI employee", false));
        cols.add(money("ui_ee", "BHTN NLĐ", "UI employee", false));
        cols.add(money("si_er", "BHXH NSDLĐ", "SI employer", false));
        cols.add(money("hi_er", "BHYT NSDLĐ", "HI employer", false));
        cols.add(money("ui_er", "BHTN NSDLĐ", "UI employer", false));
        cols.add(money("oa_od_er", "TNLĐ-BNN NSDLĐ", "OA/OD employer", false));
        cols.add(money("tu_ee", "Đoàn phí", "Union dues", false));
        cols.add(money("tu_er", "KPCĐ", "Trade-union fund", false));
        cols.add(money("family_deduction", "Giảm trừ gia cảnh", "Family deduction", false));
        cols.add(money("other_deduction", "Khoản giảm trừ khác (hưu trí tự nguyện, từ thiện)",
                "Other PIT deductions", false));
        cols.add(money("assessable", "Thu nhập tính thuế", "Assessable income", false));
        cols.add(money("pit_withheld", "Thuế TNCN đã khấu trừ", "PIT withheld", true));
        cols.add(money("net", "Thực lĩnh", "Net pay", false));
        return new Definition(CODE, "pay", "Số dư lương lũy kế đầu kỳ", "Payroll year to date (opening)", "1",
                PayrollPermissions.OPENING_LOAD, cols, List.of("employee_no", "balance_month"), false, true,
                List.of(), List.of(new ControlCheck("YTD_GROSS", "Tổng thu nhập theo tháng", "Gross pay by month"),
                        new ControlCheck("YTD_TAXABLE", "Thu nhập chịu thuế theo tháng", "Taxable income by month"),
                        new ControlCheck("YTD_PIT", "Thuế TNCN đã khấu trừ theo tháng", "PIT withheld by month"),
                        new ControlCheck("YTD_NET", "Thực lĩnh theo tháng", "Net pay by month")));
    }

    private static Column money(String key, String vi, String en, boolean required) {
        return new Column(key, vi, en, ColumnType.DECIMAL, required, null, true, null, null);
    }

    private record Parsed(UUID employmentId, UUID legalEntityId, LocalDate month, Map<String, BigDecimal> amounts) {
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        try {
            Parsed p = rowTx.execute(s -> {
                s.setRollbackOnly();
                Parsed x = parse(ctx, row);
                write(ctx, x);
                return x;
            });
            // cross-template check with the SI history of the month (warning, DESIGN §13.4)
            List<String> mismatched = rowTx.execute(s -> {
                s.setRollbackOnly();
                List<String> m = new ArrayList<>();
                for (String type : List.of("SI", "HI", "UI")) {
                    BigDecimal ytd = p.amounts().get(type + "_EE");
                    si.current(p.employmentId(), p.month(), type).filter(r -> "OPENING".equals(r.source()))
                            .ifPresent(r -> {
                                if (ytd != null && ytd.compareTo(r.eeAmount()) != 0) {
                                    m.add(type);
                                }
                            });
                }
                return m;
            });
            for (String type : mismatched) {
                out.add(RowMessage.warning(type.toLowerCase(java.util.Locale.ROOT) + "_ee", "si-history-mismatch",
                        "Số tiền " + type + " NLĐ khác với lịch sử đóng BHXH đầu kỳ của tháng",
                        "The employee " + type + " amount differs from the opening SI history of the month"));
            }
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
        return rowTx.execute(s -> si.anyRunCalculated()
                ? List.of("A payroll run was calculated: the opening year to date can no longer be rolled back")
                : gate.blocker(ctx.legalEntityId()).map(List::of).orElse(List.of()));
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        rowTx.executeWithoutResult(s -> store.deleteYtdOfJob(ctx.jobId()));
    }

    @Override
    public List<ReconciliationValue> stagedTotals(ImportContext ctx, List<ImportRow> rows) {
        Map<String, BigDecimal> sums = new TreeMap<>();
        for (ImportRow r : rows) {
            LocalDate m = r.date("balance_month");
            if (m == null) {
                continue;
            }
            for (Map.Entry<String, String> c : CHECKS.entrySet()) {
                String column = COLUMNS.entrySet().stream().filter(e -> e.getValue().equals(c.getValue()))
                        .map(Map.Entry::getKey).findFirst().orElseThrow();
                BigDecimal v = r.decimal(column);
                if (v != null) {
                    sums.merge(c.getKey() + "|" + grain(m), v, BigDecimal::add);
                }
            }
        }
        return values(sums);
    }

    @Override
    public List<ReconciliationValue> committedTotals(ImportContext ctx, List<CommittedRow> rows) {
        Map<String, BigDecimal> sums = new TreeMap<>();
        rowTx.executeWithoutResult(s -> {
            for (Ytd y : store.ytdOfJob(ctx.jobId())) {
                CHECKS.forEach((check, code) -> {
                    if (code.equals(y.code())) {
                        sums.merge(check + "|" + grain(y.month()), y.amount(), BigDecimal::add);
                    }
                });
            }
        });
        return values(sums);
    }

    private static List<ReconciliationValue> values(Map<String, BigDecimal> sums) {
        return sums.entrySet().stream().map(e -> new ReconciliationValue(e.getKey().substring(0,
                e.getKey().indexOf('|')), e.getKey().substring(e.getKey().indexOf('|') + 1), e.getValue())).toList();
    }

    static String grain(LocalDate month) {
        return month.toString().substring(0, 7);
    }

    private Parsed parse(ImportContext ctx, ImportRow row) {
        if (!ctx.openingBalance()) {
            throw ApiException.unprocessable("opening-balance-mode-required", "The payroll year to date is loaded in"
                    + " opening-balance mode (go-live) only");
        }
        if (ctx.legalEntityId() == null || ctx.asOfDate() == null) {
            throw ApiException.unprocessable("legal-entity-required", "The import job needs its legal entity and"
                    + " go-live date");
        }
        gate.requireOpen(ctx.legalEntityId());
        String no = row.text("employee_no");
        UUID emp = no == null ? null : projections.employmentByNumber(ctx.legalEntityId(), no).orElse(null);
        var profile = emp == null ? null : projections.profile(emp).orElse(null);
        if (profile == null || !authz.can(PayrollPermissions.OPENING_LOAD,
                new AuthorizationTarget.LegalEntity(profile.legalEntityId()))
                || !access.employmentVisible(emp, PayAccess.EVER)) {
            throw ApiException.unprocessable("employee-not-found", "Employee " + no + " is not known to Payroll in"
                    + " the job's legal entity");
        }
        LocalDate goLive = ctx.asOfDate().withDayOfMonth(1);
        LocalDate month = row.date("balance_month");
        if (month == null || !month.withDayOfMonth(1).isBefore(goLive)) {
            throw ApiException.unprocessable("month-not-before-go-live", "The month must be before the go-live month");
        }
        month = month.withDayOfMonth(1);
        if (month.getYear() != goLive.getYear()) {
            throw ApiException.unprocessable("month-not-in-tax-year", "Only the months of the current tax year "
                    + goLive.getYear() + " before go-live are loaded");
        }
        Map<String, BigDecimal> amounts = new TreeMap<>();
        for (Map.Entry<String, String> c : COLUMNS.entrySet()) {
            BigDecimal v = row.decimal(c.getKey());
            if (v == null) {
                continue;
            }
            if (v.signum() < 0) {
                throw ApiException.unprocessable("invalid-amount", "Amounts are 0 or more (" + c.getKey() + ")");
            }
            amounts.put(c.getValue(), v);
        }
        return new Parsed(profile.employmentId(), profile.legalEntityId(), month, amounts);
    }

    private CommitResult write(ImportContext ctx, Parsed p) {
        Map<String, BigDecimal> current = store.ytdOfMonth(p.employmentId(), p.month());
        if (!current.isEmpty()) {
            boolean same = current.size() == p.amounts().size() && p.amounts().entrySet().stream()
                    .allMatch(e -> current.containsKey(e.getKey()) && current.get(e.getKey()).compareTo(e.getValue())
                            == 0);
            if (same) {
                return CommitResult.updated("pay.ytd_balance", p.employmentId());
            }
            throw ApiException.unprocessable("opening-exists", "The month " + p.month() + " is already loaded with"
                    + " other amounts");
        }
        p.amounts().forEach((code, amount) -> store.insertYtd(new Ytd(p.employmentId(), p.legalEntityId(),
                p.month(), code, amount, ctx.jobId())));
        return CommitResult.created("pay.ytd_balance", p.employmentId());
    }
}

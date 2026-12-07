package vn.yourhrm.payroll.internal.application.pit;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.PitTax;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.payroll.internal.infra.pit.PitStore.Opening;
import vn.yourhrm.payroll.internal.infra.pit.PitStore.Withholding;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * The PIT withholding ledger (US-PAY-068..073, 083): what each run withheld ({@code pay.pit_withholding}, written with
 * the run's results and frozen at SUBMITTED, D2), the monthly PIT report and the year-to-date statement of an
 * employment (BRD §8), and the recalculation report of a residency change (US-PAY-071, BR-PAY-053): the frozen months
 * of the year from the change, recalculated with the other residency, and the difference. Payroll never changes the
 * residency (People does); the difference is settled by the finalisation or a correction run. Reads need
 * {@code pay.pit.view} on the legal entity.
 */
@Service
public class PitLedgerService {

    /** What a run writes for one employment. */
    public record Posting(UUID runId, UUID runEmployeeId, UUID employmentId, UUID personId, UUID legalEntityId,
            long legalPackVersion, CalcResult.Pit pit) {
    }

    /** One line of the monthly PIT report (per employment, all frozen runs of the month). */
    public record ReportRow(UUID employmentId, String employeeNo, String fullName, String residency, String method,
            boolean familyApplied, int dependants, BigDecimal taxable, BigDecimal exempt, BigDecimal insurance,
            BigDecimal familyDeduction, BigDecimal otherDeductions, BigDecimal assessable, BigDecimal pit,
            BigDecimal borneByEmployer, int runs) {
    }

    public record MonthlyReport(UUID legalEntityId, LocalDate taxMonth, List<ReportRow> rows, BigDecimal taxable,
            BigDecimal pit, int headcount) {
    }

    /** One month of the year-to-date statement. */
    public record YtdMonth(LocalDate taxMonth, String source, BigDecimal taxable, BigDecimal insurance,
            BigDecimal familyDeduction, BigDecimal otherDeductions, BigDecimal assessable, BigDecimal pit) {
    }

    public record YtdStatement(UUID employmentId, String employeeNo, String fullName, int taxYear,
            List<YtdMonth> months, BigDecimal taxable, BigDecimal insurance, BigDecimal familyDeduction,
            BigDecimal pit) {
    }

    /** One month of the residency recalculation (US-PAY-071). */
    public record RecalcMonth(LocalDate taxMonth, UUID legalEntityId, UUID employmentId, String residency,
            String method, BigDecimal taxable, BigDecimal insurance, BigDecimal withheld, String newResidency,
            BigDecimal recalculated, BigDecimal difference) {
    }

    /** {@code difference} = recalculated - withheld: positive = PIT still due, negative = over-withheld. */
    public record Recalculation(UUID personId, int taxYear, String residency, LocalDate fromMonth,
            List<RecalcMonth> months, BigDecimal withheld, BigDecimal recalculated, BigDecimal difference,
            List<String> notes) {
    }

    private final PitStore store;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final PitCommitmentService commitments;
    private final PayAccess access;

    PitLedgerService(PitStore store, ProjectionStore projections, AuthorizationService authz,
            ObjectProvider<LegalParameters> legal, PitCommitmentService commitments, PayAccess access) {
        this.access = access;
        this.store = store;
        this.commitments = commitments;
        this.projections = projections;
        this.authz = authz;
        this.legal = legal;
    }

    /**
     * Writes (or rewrites before SUBMITTED) the withholding of a run employee. An employee's 08/CK-TNCN commitment
     * becomes EXCEEDED when the taxable income of the year passes the threshold (US-PAY-076).
     */
    @PayTransactional
    public UUID record(Posting p) {
        CalcResult.Pit x = p.pit();
        if ("NONE".equals(x.method()) || "FLAT_10".equals(x.method())) {
            commitments.checkEmployee(p.employmentId(), p.legalEntityId(), x.taxMonth().getYear(), x.taxable());
        }
        return store.upsert(new Withholding(null, p.runId(), p.runEmployeeId(), p.employmentId(), p.personId(),
                p.legalEntityId(), x.taxMonth(), x.residency(), x.method(), x.familyApplied(), x.taxable(),
                x.exempt(), x.insurance(), x.selfDeduction(), x.dependants(), x.dependantDeduction(),
                x.otherDeductions(), x.assessable(), x.monthTotal(), x.alreadyWithheld(), x.amount(),
                x.borneByEmployer(), p.legalPackVersion(), null, null));
    }

    // ------------------------------------------------------------------------------------------ US-PAY-083

    @PayTransactional(readOnly = true)
    public MonthlyReport monthly(UUID legalEntityId, LocalDate month) {
        scope(legalEntityId);
        LocalDate m = month.withDayOfMonth(1);
        Map<UUID, List<Withholding>> byEmployment = new LinkedHashMap<>();
        // confidential employees are left out, totals and headcount included (BR-PAY-120, P19-02)
        for (Withholding w : access.visible(store.ofLegalEntity(legalEntityId, m, m.plusMonths(1)),
                Withholding::employmentId, x -> PayAccess.Window.month(x.taxMonth()))) {
            byEmployment.computeIfAbsent(w.employmentId(), k -> new ArrayList<>()).add(w);
        }
        List<ReportRow> rows = new ArrayList<>();
        for (Map.Entry<UUID, List<Withholding>> e : byEmployment.entrySet()) {
            List<Withholding> ws = e.getValue();
            Withholding last = ws.getLast();
            Optional<ProfileRow> p = projections.profile(e.getKey());
            rows.add(new ReportRow(e.getKey(), p.map(ProfileRow::employeeNo).orElse(null),
                    p.map(ProfileRow::fullName).orElse(null), last.residency(), last.method(), last.familyApplied(),
                    last.dependants(), sum(ws, Withholding::taxable), sum(ws, Withholding::exempt),
                    sum(ws, Withholding::siDeduction),
                    sum(ws, Withholding::selfDeduction).add(sum(ws, Withholding::dependantDeduction)),
                    sum(ws, Withholding::otherDeduction), last.assessable(), sum(ws, Withholding::pit),
                    sum(ws, Withholding::borneByEmployer), ws.size()));
        }
        rows.sort(java.util.Comparator.comparing(r -> r.employeeNo() == null ? "" : r.employeeNo()));
        return new MonthlyReport(legalEntityId, m, rows,
                rows.stream().map(ReportRow::taxable).reduce(BigDecimal.ZERO, BigDecimal::add),
                rows.stream().map(ReportRow::pit).reduce(BigDecimal.ZERO, BigDecimal::add), rows.size());
    }

    @PayTransactional(readOnly = true)
    public YtdStatement ytd(UUID employmentId, int taxYear) {
        ProfileRow p = projections.profile(employmentId)
                .filter(x -> access.canEmployee(PayrollPermissions.PIT_VIEW, x.legalEntityId(), employmentId,
                        PayAccess.Window.year(taxYear)))
                .orElseThrow(() -> ApiException.notFound("employment", employmentId));
        return statement(p, taxYear);
    }

    /** The year-to-date statement of a visible employment (the caller checked the scope: C&amp;B or ESS SELF). */
    YtdStatement statement(ProfileRow p, int taxYear) {
        UUID employmentId = p.employmentId();
        Map<LocalDate, YtdMonth> months = new java.util.TreeMap<>();
        for (Opening o : store.openingOfPersonYear(p.personId(), taxYear)) {
            if (!o.employmentId().equals(employmentId)) {
                continue;
            }
            YtdMonth cur = months.getOrDefault(o.month(), new YtdMonth(o.month(), "OPENING", BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
            BigDecimal a = o.amount();
            months.put(o.month(), switch (o.code()) {
                case "TAXABLE" -> new YtdMonth(cur.taxMonth(), cur.source(), cur.taxable().add(a), cur.insurance(),
                        cur.familyDeduction(), cur.otherDeductions(), cur.assessable(), cur.pit());
                case "SI_EE", "HI_EE", "UI_EE" -> new YtdMonth(cur.taxMonth(), cur.source(), cur.taxable(),
                        cur.insurance().add(a), cur.familyDeduction(), cur.otherDeductions(), cur.assessable(),
                        cur.pit());
                case "FAMILY_DEDUCTION" -> new YtdMonth(cur.taxMonth(), cur.source(), cur.taxable(),
                        cur.insurance(), cur.familyDeduction().add(a), cur.otherDeductions(), cur.assessable(),
                        cur.pit());
                case "OTHER_DEDUCTION" -> new YtdMonth(cur.taxMonth(), cur.source(), cur.taxable(),
                        cur.insurance(), cur.familyDeduction(), cur.otherDeductions().add(a), cur.assessable(),
                        cur.pit());
                case "ASSESSABLE" -> new YtdMonth(cur.taxMonth(), cur.source(), cur.taxable(), cur.insurance(),
                        cur.familyDeduction(), cur.otherDeductions(), cur.assessable().add(a), cur.pit());
                case "PIT_WITHHELD" -> new YtdMonth(cur.taxMonth(), cur.source(), cur.taxable(), cur.insurance(),
                        cur.familyDeduction(), cur.otherDeductions(), cur.assessable(), cur.pit().add(a));
                default -> cur;
            });
        }
        Map<LocalDate, List<Withholding>> runs = new LinkedHashMap<>();
        store.ofPersonYear(p.personId(), taxYear).stream().filter(w -> w.employmentId().equals(employmentId))
                .forEach(w -> runs.computeIfAbsent(w.taxMonth(), k -> new ArrayList<>()).add(w));
        runs.forEach((m, ws) -> {
            YtdMonth run = new YtdMonth(m, "RUN", sum(ws, Withholding::taxable), sum(ws, Withholding::siDeduction),
                    sum(ws, Withholding::selfDeduction).add(sum(ws, Withholding::dependantDeduction)),
                    sum(ws, Withholding::otherDeduction), ws.getLast().assessable(), sum(ws, Withholding::pit));
            YtdMonth open = months.get(m);
            months.put(m, open == null ? run : new YtdMonth(m, "OPENING+RUN", open.taxable().add(run.taxable()),
                    open.insurance().add(run.insurance()), open.familyDeduction().add(run.familyDeduction()),
                    open.otherDeductions().add(run.otherDeductions()), run.assessable(), open.pit().add(run.pit())));
        });
        List<YtdMonth> list = List.copyOf(months.values());
        return new YtdStatement(employmentId, p.employeeNo(), p.fullName(), taxYear, list,
                list.stream().map(YtdMonth::taxable).reduce(BigDecimal.ZERO, BigDecimal::add),
                list.stream().map(YtdMonth::insurance).reduce(BigDecimal.ZERO, BigDecimal::add),
                list.stream().map(YtdMonth::familyDeduction).reduce(BigDecimal.ZERO, BigDecimal::add),
                list.stream().map(YtdMonth::pit).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    /** The monthly report as an Excel sheet (US-PAY-083). */
    @PayTransactional(readOnly = true)
    public byte[] monthlyXlsx(UUID legalEntityId, LocalDate month) {
        MonthlyReport r = monthly(legalEntityId, month);
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("PIT " + r.taxMonth().toString().substring(0, 7));
            String[] head = {"Mã NV", "Họ và tên", "Cư trú", "Phương pháp", "Giảm trừ gia cảnh", "Số NPT",
                "Thu nhập chịu thuế", "Thu nhập miễn thuế", "Bảo hiểm bắt buộc", "Giảm trừ gia cảnh (số tiền)",
                "Giảm trừ khác", "Thu nhập tính thuế", "Thuế TNCN đã khấu trừ", "Thuế NSDLĐ chịu thay", "Số lần chi"};
            Row h = sh.createRow(0);
            for (int i = 0; i < head.length; i++) {
                h.createCell(i).setCellValue(head[i]);
            }
            int n = 1;
            for (ReportRow x : r.rows()) {
                Row row = sh.createRow(n++);
                row.createCell(0).setCellValue(x.employeeNo() == null ? "" : x.employeeNo());
                row.createCell(1).setCellValue(x.fullName() == null ? "" : x.fullName());
                row.createCell(2).setCellValue(x.residency());
                row.createCell(3).setCellValue(x.method());
                row.createCell(4).setCellValue(x.familyApplied() ? "x" : "");
                row.createCell(5).setCellValue(String.valueOf(x.dependants()));
                BigDecimal[] amounts = {x.taxable(), x.exempt(), x.insurance(), x.familyDeduction(),
                    x.otherDeductions(), x.assessable(), x.pit(), x.borneByEmployer()};
                for (int i = 0; i < amounts.length; i++) {
                    row.createCell(6 + i).setCellValue(amounts[i].toPlainString());
                }
                row.createCell(14).setCellValue(String.valueOf(x.runs()));
            }
            Row total = sh.createRow(n);
            total.createCell(0).setCellValue("Tổng cộng");
            total.createCell(6).setCellValue(r.taxable().toPlainString());
            total.createCell(12).setCellValue(r.pit().toPlainString());
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------------------------------ US-PAY-071

    /**
     * Recalculates the frozen months of {@code taxYear} from {@code fromMonth} with {@code residency} (default: the
     * person's current residency and its start). A resident month counts the family deduction on the PIT-primary
     * employment with the dependants registered for the month.
     */
    @PayTransactional(readOnly = true)
    public Recalculation residencyRecalculation(UUID personId, int taxYear, String residency, LocalDate fromMonth) {
        List<String> notes = new ArrayList<>();
        List<Withholding> rows = access.visible(store.ofPersonYear(personId, taxYear).stream()
                .filter(w -> authz.can(PayrollPermissions.PIT_VIEW,
                        new AuthorizationTarget.LegalEntity(w.legalEntityId())))
                .toList(), Withholding::employmentId, w -> PayAccess.Window.year(taxYear));
        if (rows.isEmpty()) {
            throw ApiException.notFound("PIT withholding of the person", personId);
        }
        Optional<ProfileRow> profile = projections.profile(rows.getLast().employmentId());
        String target = residency != null ? residency.strip().toUpperCase(java.util.Locale.ROOT)
                : profile.map(ProfileRow::taxResidency).orElse(null);
        if (!"RESIDENT".equals(target) && !"NON_RESIDENT".equals(target)) {
            throw ApiException.unprocessable("invalid-residency", "The residency is RESIDENT or NON_RESIDENT");
        }
        LocalDate from = fromMonth != null ? fromMonth.withDayOfMonth(1)
                : profile.map(ProfileRow::taxResidencyFrom).filter(d -> d.getYear() == taxYear)
                        .map(d -> d.withDayOfMonth(1)).orElse(LocalDate.of(taxYear, 1, 1));
        // per month and employment: every frozen run of the month
        Map<String, List<Withholding>> groups = new LinkedHashMap<>();
        for (Withholding w : rows) {
            if (!w.taxMonth().isBefore(from)) {
                groups.computeIfAbsent(w.taxMonth() + "|" + w.employmentId(), k -> new ArrayList<>()).add(w);
            }
        }
        Map<UUID, Boolean> primary = new HashMap<>();
        List<RecalcMonth> months = new ArrayList<>();
        for (List<Withholding> ws : groups.values()) {
            Withholding last = ws.getLast();
            LocalDate monthEnd = last.taxMonth().plusMonths(1).minusDays(1);
            BigDecimal taxable = sum(ws, Withholding::taxable);
            BigDecimal ins = sum(ws, Withholding::siDeduction);
            BigDecimal other = sum(ws, Withholding::otherDeduction);
            BigDecimal withheld = sum(ws, Withholding::pit);
            LegalSource ls = legalSource(last.legalEntityId());
            PitTax.Result r;
            if ("NON_RESIDENT".equals(target)) {
                r = PitTax.nonResidentMonth(taxable, ls, monthEnd);
            } else {
                boolean family = primary.computeIfAbsent(last.employmentId(),
                        e -> isPrimary(personId, e, last.taxMonth(), monthEnd));
                int deps = family ? projections.dependantCount(last.employmentId(), last.taxMonth()) : 0;
                r = PitTax.residentMonth(taxable, ins, other, family, deps, ls, monthEnd);
            }
            if (last.residency().equals(target)) {
                notes.add("already-" + target.toLowerCase(java.util.Locale.ROOT) + ": " + last.taxMonth());
            }
            months.add(new RecalcMonth(last.taxMonth(), last.legalEntityId(), last.employmentId(), last.residency(),
                    last.method(), taxable, ins, withheld, target, r.tax(), r.tax().subtract(withheld)));
        }
        BigDecimal withheld = months.stream().map(RecalcMonth::withheld).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal recalculated = months.stream().map(RecalcMonth::recalculated)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Recalculation(personId, taxYear, target, from, months, withheld, recalculated,
                recalculated.subtract(withheld), notes);
    }

    /** The employment claims the family deduction at the month end (a single employment claims it by default). */
    private boolean isPrimary(UUID personId, UUID employmentId, LocalDate month, LocalDate monthEnd) {
        int[] c = store.familyClaims(personId, month, monthEnd, monthEnd);
        return c[0] <= 1 && c[1] == 0 || store.claimsFamily(employmentId, monthEnd);
    }

    private LegalSource legalSource(UUID legalEntityId) {
        LegalParameters lp = legal.getIfAvailable();
        return (key, asOf) -> lp == null ? Optional.empty()
                : lp.value(key, new LegalParameters.Scope(legalEntityId, null), asOf).map(LegalParameters.Value::value);
    }

    private void scope(UUID legalEntityId) {
        if (!authz.can(PayrollPermissions.PIT_VIEW, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }

    private static BigDecimal sum(List<Withholding> ws, java.util.function.Function<Withholding, BigDecimal> f) {
        return ws.stream().map(f).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}

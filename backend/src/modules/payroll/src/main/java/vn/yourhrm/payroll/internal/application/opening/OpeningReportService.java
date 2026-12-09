package vn.yourhrm.payroll.internal.application.opening;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.opening.OpeningStore;
import vn.yourhrm.payroll.internal.infra.opening.OpeningStore.EmployeeAmount;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceCompleteness;

/**
 * Reconciliation report and sign-off of the payroll opening balances of a legal entity (US-PAY-106, BR-PAY-122): the
 * control totals per month and balance code of everything loaded before the go-live month (OB_YTD_PAYROLL,
 * OB_SI_HISTORY, OB_LOAN) for the customer to tie out against their last payroll, and per employee the differences
 * found: {@code MISSING_MONTH} (a month of the tax year, from the hire month, without a year-to-date row: blocks
 * go-live, BR-SAAS-089) and {@code SI_MISMATCH} (the year-to-date employee SI / HI / UI differs from the SI history of
 * the month). The customer's C&amp;B lead signs the report off ({@code pay.opening.signoff}); the signed totals and
 * their hash are kept, a later sign-off supersedes the earlier one. Open differences need an explicit acceptance
 * with a note (P12-06). The per-job control-sheet reconciliation and its sign-off remain Core's import engine.
 */
@Service
public class OpeningReportService implements OpeningBalanceCompleteness {

    public record Total(String month, String source, String code, BigDecimal amount) {
    }

    public record EmployeeIssues(UUID employmentId, String employeeNo, String fullName, List<String> issues) {
    }

    public record SignoffView(UUID id, String totalsSha256, int issueCount, String note, UUID signedBy,
            Instant signedAt) {
    }

    /**
     * @param lockedSince the first approved REGULAR run's period (US-PAY-107), null while open
     * @param totalsSha256 hash of the totals (what a sign-off signs)
     */
    public record Report(UUID legalEntityId, int taxYear, LocalDate goLiveMonth, LocalDate lockedSince,
            List<Total> totals, List<EmployeeIssues> employees, int issueCount, String totalsSha256,
            SignoffView signoff) {
    }

    public record SignoffRequest(UUID legalEntityId, LocalDate goLiveMonth, Boolean acceptDifferences, String note) {
    }

    private final OpeningStore store;
    private final OpeningBalanceGate gate;
    private final AuthorizationService authz;
    private final PayAccess access;

    OpeningReportService(OpeningStore store, OpeningBalanceGate gate, AuthorizationService authz,
            PayAccess access) {
        this.access = access;
        this.store = store;
        this.gate = gate;
        this.authz = authz;
    }

    @PayTransactional(readOnly = true)
    public Report report(UUID legalEntityId, LocalDate goLiveMonth) {
        scope(legalEntityId, PayrollPermissions.OPENING_LOAD);
        return shown(build(legalEntityId, goLiveMonth));
    }

    /**
     * The totals (what the sign-off signs) and the issue count stay; the per-employee issues of confidential employees
     * are left out (BR-PAY-120, P19-02).
     */
    private Report shown(Report r) {
        return new Report(r.legalEntityId(), r.taxYear(), r.goLiveMonth(), r.lockedSince(), r.totals(),
                access.visible(r.employees(), EmployeeIssues::employmentId, e -> PayAccess.EVER), r.issueCount(),
                r.totalsSha256(), r.signoff());
    }

    /** BR-SAAS-089 for the SaaS go-live gate: the MISSING_MONTH differences per employee (system call, no scope). */
    @Override
    @PayTransactional(readOnly = true)
    public List<MissingMonths> missingMonths(UUID legalEntityId, LocalDate goLiveMonth) {
        List<MissingMonths> out = new ArrayList<>();
        for (EmployeeIssues e : build(legalEntityId, goLiveMonth).employees()) {
            List<String> months = e.issues().stream().filter(i -> i.startsWith("MISSING_MONTH:"))
                    .map(i -> i.substring("MISSING_MONTH:".length())).toList();
            if (!months.isEmpty()) {
                out.add(new MissingMonths(e.employeeNo(), months));
            }
        }
        return out;
    }

    @PayTransactional
    public Report signOff(SignoffRequest r) {
        scope(r.legalEntityId(), PayrollPermissions.OPENING_SIGNOFF);
        gate.requireOpen(r.legalEntityId());
        Report rep = build(r.legalEntityId(), r.goLiveMonth());
        if (rep.totals().isEmpty()) {
            throw ApiException.conflict("nothing-to-sign", "No payroll opening balance is loaded for the legal"
                    + " entity");
        }
        String note = r.note() == null || r.note().isBlank() ? null : r.note().strip();
        if (rep.issueCount() > 0 && (!Boolean.TRUE.equals(r.acceptDifferences()) || note == null)) {
            throw ApiException.conflict("differences-open", rep.issueCount() + " differences are open: fix them or"
                    + " accept them with a note");
        }
        store.insertSignoff(r.legalEntityId(), rep.taxYear(), rep.goLiveMonth(), totalsJson(rep.totals()),
                rep.totalsSha256(), rep.issueCount(), note);
        return shown(build(r.legalEntityId(), r.goLiveMonth()));
    }

    private Report build(UUID le, LocalDate goLive) {
        if (goLive == null) {
            throw ApiException.unprocessable("go-live-month-required", "The go-live month is required");
        }
        LocalDate g = goLive.withDayOfMonth(1);
        int year = g.getYear();
        List<EmployeeAmount> amounts = store.amounts(le, year, g);
        Map<String, BigDecimal> sums = new TreeMap<>();
        Map<UUID, Map<String, BigDecimal>> byEmployee = new LinkedHashMap<>();
        for (EmployeeAmount a : amounts) {
            String month = a.month().toString().substring(0, 7);
            sums.merge(month + "|" + a.source() + "|" + a.code(), a.amount(), BigDecimal::add);
            byEmployee.computeIfAbsent(a.employmentId(), k -> new TreeMap<>())
                    .merge(month + "|" + a.source() + "|" + a.code(), a.amount(), BigDecimal::add);
        }
        List<Total> totals = sums.entrySet().stream().map(e -> {
            String[] k = e.getKey().split("\\|");
            return new Total(k[0], k[1], k[2], e.getValue());
        }).toList();

        List<EmployeeIssues> employees = new ArrayList<>();
        int issues = 0;
        LocalDate yearStart = LocalDate.of(year, 1, 1);
        for (Object[] e : store.employedBefore(le, yearStart, g)) {
            UUID emp = (UUID) e[0];
            LocalDate hire = (LocalDate) e[3];
            LocalDate end = (LocalDate) e[4];
            Map<String, BigDecimal> mine = byEmployee.getOrDefault(emp, Map.of());
            List<String> found = new ArrayList<>();
            LocalDate m = hire.isAfter(yearStart) ? hire.withDayOfMonth(1) : yearStart;
            for (; m.isBefore(g); m = m.plusMonths(1)) {
                if (end != null && end.isBefore(m)) {
                    break;
                }
                String key = m.toString().substring(0, 7);
                boolean any = mine.keySet().stream().anyMatch(k -> k.startsWith(key + "|YTD|"));
                if (!any) {
                    found.add("MISSING_MONTH:" + key);
                    continue;
                }
                for (String type : List.of("SI", "HI", "UI")) {
                    BigDecimal ytd = mine.get(key + "|YTD|" + type + "_EE");
                    BigDecimal si = mine.get(key + "|SI|" + type + "_EE");
                    if (ytd != null && si != null && ytd.compareTo(si) != 0) {
                        found.add("SI_MISMATCH:" + key + ":" + type);
                    }
                }
            }
            if (!found.isEmpty()) {
                issues += found.size();
                employees.add(new EmployeeIssues(emp, (String) e[1], (String) e[2], found));
            }
        }
        String sha = CanonicalJson.sha256Hex(totalsJson(totals));
        SignoffView signoff = store.currentSignoff(le, year).map(s -> new SignoffView(s.id(), s.totalsSha256(),
                s.issueCount(), s.note(), s.signedBy(), s.signedAt())).orElse(null);
        return new Report(le, year, g, gate.lockedSince(le).orElse(null), totals, employees, issues, sha, signoff);
    }

    private static String totalsJson(List<Total> totals) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Total t : totals) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("month", t.month());
            m.put("source", t.source());
            m.put("code", t.code());
            m.put("amount", t.amount().stripTrailingZeros().toPlainString());
            rows.add(m);
        }
        return CanonicalJson.write(rows);
    }

    private void scope(UUID legalEntityId, String permission) {
        if (legalEntityId == null || !authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }
}

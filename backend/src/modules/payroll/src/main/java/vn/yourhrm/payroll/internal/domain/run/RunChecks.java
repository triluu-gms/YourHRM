package vn.yourhrm.payroll.internal.domain.run;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;

/**
 * The exception report of a run (BR-PAY-074, BR-PAY-081, US-PAY-031/033): what is checked per employee after the
 * calculation and per run before submit, and at which level. Each check has a default level, BLOCK (the run cannot be
 * submitted) or WARN (shown); the tenant may change it per legal entity with the setting
 * {@code pay.run_exception_levels} ({@code {"BANK_MISSING": "BLOCK", "NET_ZERO": "OFF"}}). Kernel exceptions keep
 * their code (ERROR = BLOCK, WARNING = WARN by default; a dated code such as {@code below-minimum-wage:2027-01-01} is
 * configured by its prefix). Nothing is ever corrected automatically (BR-PAY-027).
 */
public final class RunChecks {

    public static final String BLOCK = "BLOCK";
    public static final String WARN = "WARN";
    public static final String OFF = "OFF";

    // employee level
    public static final String NET_NEGATIVE = "NET_NEGATIVE";
    public static final String NET_ZERO = "NET_ZERO";
    public static final String NET_BELOW_PCT = "NET_BELOW_PCT";
    public static final String VARIANCE_ABOVE_THRESHOLD = "VARIANCE_ABOVE_THRESHOLD";
    public static final String BANK_MISSING = "BANK_MISSING";
    public static final String TAX_CODE_INVALID = "TAX_CODE_INVALID";
    public static final String SI_NUMBER_MISSING = "SI_NUMBER_MISSING";
    public static final String LEAVER_PAID = "LEAVER_PAID";
    public static final String INSURANCE_DECISION_MISSING = "INSURANCE_DECISION_MISSING";
    public static final String CALCULATION_ERROR = "CALCULATION_ERROR";
    /** BR-PAY-022/024, BR-PPL-051 (decision PPL-Q1): a probation % is paid after the employee's probation ended. */
    public static final String PROBATION_PAY_AFTER_END = "PROBATION_PAY_AFTER_END";
    /**
     * BR-PAY-013 (decision PAY-P2-02): a foreign-currency salary was converted with the default policy (BANK_BUY on
     * the pay date) because the legal entity has no {@code pay.fx_policy}. WARN, never blocks the run; also a close rule
     * of BR-PAY-080 ({@code CloseBlocks.FX_DEFAULT_POLICY}).
     */
    public static final String FX_DEFAULT_POLICY = "FX_DEFAULT_POLICY";

    /**
     * BR-PAY-064, PAY-P2-19: the legal entity taxes retro pay in its origin month but the origin month's legal values
     * are missing, so the retro was taxed in the payment month. WARN by default (never silent).
     */
    public static final String PIT_RETRO_ORIGIN_PARAMS_MISSING = "PIT_RETRO_ORIGIN_PARAMS_MISSING";

    /**
     * BR-PAY-079, PAY-P2-35: re-paying a reversed month while retro deltas of that month (origin = the REVERSED run) were
     * already paid by a later run; the re-payment may pay them twice. WARN by default; C&amp;B enter a recovery deduction.
     */
    public static final String RETRO_PAID_ON_REVERSED_ORIGIN = "RETRO_PAID_ON_REVERSED_ORIGIN";

    /**
     * BR-PAY-111 (decision PAY-P2-25): People returned more active salary accounts than the net may be split into
     * ({@value #MAX_SALARY_ACCOUNTS}); Payroll does not pick the accounts itself.
     */
    public static final String BANK_ACCOUNTS_ABOVE_LIMIT = "BANK_ACCOUNTS_ABOVE_LIMIT";
    /** BR-PAY-111: the net is split into at most 2 bank accounts (plus cash). */
    // Decision PAY-P2C-10: People refuses a third ACTIVE salary account at entry (create, ESS approval, date change:
    // 422 too-many-salary-accounts); this BLOCK stays as Payroll's safety net for older or imported data
    public static final int MAX_SALARY_ACCOUNTS = 2;
    // run level
    public static final String ATTENDANCE_NOT_CLOSED = "ATTENDANCE_NOT_CLOSED";
    public static final String ATTENDANCE_STALE = "ATTENDANCE_STALE";
    public static final String INPUTS_CHANGED = "INPUTS_CHANGED";
    public static final String POPULATION_DIFFERENCE = "POPULATION_DIFFERENCE";

    private static final Map<String, String> DEFAULTS = Map.ofEntries(
            Map.entry(NET_NEGATIVE, BLOCK), Map.entry(NET_ZERO, WARN), Map.entry(NET_BELOW_PCT, WARN),
            Map.entry(VARIANCE_ABOVE_THRESHOLD, WARN), Map.entry(BANK_MISSING, WARN),
            Map.entry(TAX_CODE_INVALID, WARN), Map.entry(SI_NUMBER_MISSING, WARN), Map.entry(LEAVER_PAID, WARN),
            Map.entry(INSURANCE_DECISION_MISSING, WARN), Map.entry(CALCULATION_ERROR, BLOCK),
            Map.entry(PROBATION_PAY_AFTER_END, WARN), Map.entry(FX_DEFAULT_POLICY, WARN),
            Map.entry(PIT_RETRO_ORIGIN_PARAMS_MISSING, WARN), Map.entry(RETRO_PAID_ON_REVERSED_ORIGIN, WARN),
            Map.entry(BANK_ACCOUNTS_ABOVE_LIMIT, BLOCK),
            Map.entry(ATTENDANCE_NOT_CLOSED, BLOCK), Map.entry(ATTENDANCE_STALE, BLOCK),
            Map.entry(INPUTS_CHANGED, BLOCK), Map.entry(POPULATION_DIFFERENCE, WARN));

    /** One exception of the report. */
    public record Finding(String code, String severity, String message) {
    }

    /**
     * Thresholds of the checks ({@code pay.run_exception_thresholds}): {@code netFloorPct} = the net must be at
     * least this percentage of the gross (0 = off); {@code variancePct} = the net may differ at most this much from
     * the employee's last approved regular run (0 = off).
     */
    public record Thresholds(BigDecimal netFloorPct, BigDecimal variancePct) {

        public static final Thresholds DEFAULT = new Thresholds(BigDecimal.ZERO, new BigDecimal("30"));
    }

    /**
     * What the employee-level checks need besides the result. {@code probationPayAfterEnd}: the last probation day
     * when a salary version with a probation % is in force in the period after it (see {@link #probationPayAfterEnd}),
     * else null. {@code fxDefaultPolicy}: a foreign-currency salary was converted with the default policy
     * (PAY-P2-02).
     */
    public record EmployeeFacts(boolean bankKnown, String taxCodeProblem, boolean siNumberKnown, boolean insured,
            boolean leftBeforePeriod, boolean insuranceDecisionKnown, BigDecimal previousNet, boolean regular,
            LocalDate probationPayAfterEnd, boolean fxDefaultPolicy) {

        public EmployeeFacts(boolean bankKnown, String taxCodeProblem, boolean siNumberKnown, boolean insured,
                boolean leftBeforePeriod, boolean insuranceDecisionKnown, BigDecimal previousNet, boolean regular) {
            this(bankKnown, taxCodeProblem, siNumberKnown, insured, leftBeforePeriod, insuranceDecisionKnown,
                    previousNet, regular, null, false);
        }

        public EmployeeFacts(boolean bankKnown, String taxCodeProblem, boolean siNumberKnown, boolean insured,
                boolean leftBeforePeriod, boolean insuranceDecisionKnown, BigDecimal previousNet, boolean regular,
                LocalDate probationPayAfterEnd) {
            this(bankKnown, taxCodeProblem, siNumberKnown, insured, leftBeforePeriod, insuranceDecisionKnown,
                    previousNet, regular, probationPayAfterEnd, false);
        }
    }

    /**
     * BR-PAY-022/024 (decision PPL-Q1): whether a salary version with a probation % is in force on a day of
     * {@code [from, to]} after {@code probationEnd} (the last probation day, from People's contract). People normally
     * starts a 100 % version the day after; this catches a version it could not split (or one corrected by hand).
     * Nothing to check without a known probation end.
     */
    public static boolean probationPayAfterEnd(List<SalaryTerms> salaries, LocalDate probationEnd, LocalDate from,
            LocalDate to) {
        if (probationEnd == null || salaries == null) {
            return false;
        }
        LocalDate firstFull = probationEnd.plusDays(1);
        for (SalaryTerms s : salaries) {
            if (s.probationPct() == null || s.probationPct().compareTo(BigDecimal.valueOf(100)) >= 0) {
                continue;
            }
            LocalDate start = max(max(s.validFrom(), firstFull), from);
            LocalDate end = s.validTo() == null ? to : min(s.validTo().minusDays(1), to);
            if (!start.isAfter(end)) {
                return true;
            }
        }
        return false;
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        return a == null ? b : a.isAfter(b) ? a : b;
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    private RunChecks() {
    }

    /** The level of a code: the tenant's override (by full code, then by prefix before ':'), else the default. */
    public static String level(String code, String fallback, Map<String, String> overrides) {
        if (overrides != null) {
            String v = overrides.get(code);
            if (v == null && code.indexOf(':') > 0) {
                v = overrides.get(code.substring(0, code.indexOf(':')));
            }
            if (v != null && (BLOCK.equals(v) || WARN.equals(v) || OFF.equals(v))) {
                return v;
            }
        }
        return DEFAULTS.getOrDefault(code, fallback);
    }

    /** The findings of one employee: the kernel's exceptions and the run checks, levels applied, OFF left out. */
    public static List<Finding> employee(CalcResult r, EmployeeFacts f, Thresholds t, Map<String, String> levels) {
        List<Finding> out = new ArrayList<>();
        for (CalcResult.Exception e : r.exceptions()) {
            add(out, e.code(), "ERROR".equals(e.severity()) ? BLOCK : WARN, e.message(), levels);
        }
        BigDecimal net = r.totals().net();
        BigDecimal gross = r.totals().gross();
        if (net.signum() < 0) {
            add(out, NET_NEGATIVE, BLOCK, "The net pay is negative", levels);
        } else if (net.signum() == 0 && f.regular() && !f.leftBeforePeriod()) {
            add(out, NET_ZERO, WARN, "The net pay is zero", levels);
        }
        if (t.netFloorPct() != null && t.netFloorPct().signum() > 0 && gross.signum() > 0 && net.signum() >= 0
                && net.multiply(BigDecimal.valueOf(100)).compareTo(gross.multiply(t.netFloorPct())) < 0) {
            add(out, NET_BELOW_PCT, WARN, "The net pay is below " + t.netFloorPct().stripTrailingZeros()
                    .toPlainString() + "% of the gross", levels);
        }
        if (t.variancePct() != null && t.variancePct().signum() > 0 && f.previousNet() != null
                && f.previousNet().signum() > 0 && f.regular()) {
            BigDecimal pct = net.subtract(f.previousNet()).abs().multiply(BigDecimal.valueOf(100))
                    .divide(f.previousNet(), 2, RoundingMode.HALF_UP);
            if (pct.compareTo(t.variancePct()) > 0) {
                add(out, VARIANCE_ABOVE_THRESHOLD, WARN, "The net pay differs by " + pct.toPlainString()
                        + "% from the last approved regular run", levels);
            }
        }
        if (!f.bankKnown() && net.signum() > 0) {
            add(out, BANK_MISSING, WARN, "No bank account is known for the employee", levels);
        }
        if (f.taxCodeProblem() != null) {
            add(out, TAX_CODE_INVALID, WARN, "Personal tax code: " + f.taxCodeProblem(), levels);
        }
        if (f.insured() && !f.siNumberKnown()) {
            add(out, SI_NUMBER_MISSING, WARN, "The employee has no SI number", levels);
        }
        if (f.leftBeforePeriod() && net.signum() > 0) {
            add(out, LEAVER_PAID, WARN, "The employment ended before the period but is paid", levels);
        }
        if (!f.insuranceDecisionKnown() && f.regular()) {
            add(out, INSURANCE_DECISION_MISSING, WARN, "No insurance participation decision is known", levels);
        }
        if (f.probationPayAfterEnd() != null) {
            add(out, PROBATION_PAY_AFTER_END, WARN, "A probation pay % is still applied after the probation ended on "
                    + f.probationPayAfterEnd() + "; check the salary record in People", levels);
        }
        if (f.fxDefaultPolicy()) {
            add(out, FX_DEFAULT_POLICY, WARN, "No exchange-rate policy is configured: the default (BANK_BUY on the"
                    + " pay date) was used", levels);
        }
        return out;
    }

    /**
     * PAY-P2-19: one finding (WARN unless the tenant changed the level) when retro pay of {@code originMonths} was taxed
     * in the payment month because the origin months' legal values are missing under ORIGIN_MONTH; none when empty.
     */
    public static List<Finding> pitRetroOriginParamsMissing(List<String> originMonths, Map<String, String> levels) {
        List<Finding> out = new ArrayList<>();
        if (originMonths != null && !originMonths.isEmpty()) {
            add(out, PIT_RETRO_ORIGIN_PARAMS_MISSING, WARN, "The legal parameters of origin month(s) "
                    + String.join(", ", originMonths.stream().map(m -> m.length() >= 7 ? m.substring(0, 7) : m)
                            .toList())
                    + " are missing: the retro pay was taxed with the payment month's parameters", levels);
        }
        return out;
    }

    /** PAY-P2-35: {@link #RETRO_PAID_ON_REVERSED_ORIGIN} when retro of the reversed month was already paid. */
    public static List<Finding> retroPaidOnReversedOrigin(BigDecimal paid, Map<String, String> levels) {
        List<Finding> out = new ArrayList<>();
        if (paid != null && paid.signum() != 0) {
            add(out, RETRO_PAID_ON_REVERSED_ORIGIN, WARN, "Retro pay of " + paid.stripTrailingZeros().toPlainString()
                    + " for this month was already paid by a later run while its origin run is reversed: enter a"
                    + " recovery deduction if this run pays it again", levels);
        }
        return out;
    }

    /**
     * {@code findings} plus {@link #BANK_ACCOUNTS_ABOVE_LIMIT} (BLOCK by default) when an employee to be paid has more
     * than {@value #MAX_SALARY_ACCOUNTS} active salary accounts (BR-PAY-111, decision PAY-P2-25).
     */
    public static List<Finding> withAccountLimit(List<Finding> findings, int activeAccounts, BigDecimal net,
            Map<String, String> levels) {
        List<Finding> out = new ArrayList<>(findings);
        if (activeAccounts > MAX_SALARY_ACCOUNTS && net != null && net.signum() > 0) {
            add(out, BANK_ACCOUNTS_ABOVE_LIMIT, BLOCK, "The employee has " + activeAccounts + " active salary"
                    + " accounts in People; the net pay is split into at most " + MAX_SALARY_ACCOUNTS
                    + " accounts (plus cash): close the extra accounts in People", levels);
        }
        return out;
    }

    /** A calculation that failed: one BLOCK finding with the error code. */
    public static List<Finding> error(String code, String message, Map<String, String> levels) {
        List<Finding> out = new ArrayList<>();
        add(out, CALCULATION_ERROR + ":" + code, BLOCK, message, levels);
        return out;
    }

    public static Finding run(String code, String message, Map<String, String> levels) {
        String l = level(code, BLOCK, levels);
        return OFF.equals(l) ? null : new Finding(code, l, message);
    }

    /** The employee status: ERROR (failed), EXCEPTION (a BLOCK), WARNING, or OK. */
    public static String status(boolean failed, List<Finding> findings) {
        if (failed) {
            return "ERROR";
        }
        if (findings.stream().anyMatch(x -> BLOCK.equals(x.severity()))) {
            return "EXCEPTION";
        }
        return findings.isEmpty() ? "OK" : "WARNING";
    }

    private static void add(List<Finding> out, String code, String fallback, String message,
            Map<String, String> levels) {
        String l = level(code, fallback, levels);
        if (!OFF.equals(l)) {
            out.add(new Finding(code, l, message));
        }
    }
}

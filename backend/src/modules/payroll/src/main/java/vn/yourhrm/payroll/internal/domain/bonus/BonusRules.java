package vn.yourhrm.payroll.internal.domain.bonus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Period;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Eligibility and proration of the 13th-month salary and the Tết bonus (BR-PAY-070 / BR-PAY-077 phase-2 part, R2-14;
 * Payroll P2 Dev2), pure. The amounts are company policy, not law: the rule is the tenant's.
 *
 * <ol>
 * <li>Not employed at all in the bonus year: {@link #NOT_EMPLOYED}.</li>
 * <li>Excluded worker category or contract type: {@link #EXCLUDED_CATEGORY} / {@link #EXCLUDED_CONTRACT}.</li>
 * <li>Left before the reference date: {@link #LEAVER} when the rule excludes leavers, else prorated.</li>
 * <li>Service (whole months from the hire date to the reference date, or to the day after the last day for a leaver)
 * under the minimum: {@link #SERVICE_TOO_SHORT}.</li>
 * <li>Proration over the bonus year: NONE (factor 1; a prorated leaver is prorated by months), MONTHS_WORKED (months
 * with at least {@code monthMinDays} employed days / 12) or DAYS_WORKED (employed days / days of the year). A person
 * still employed at the computation counts as employed until the end of the year.</li>
 * <li>Basis: a fixed amount, the base salary at the reference date (the last day for a leaver), or the average base
 * salary of the months employed; times the multiplier. No basis: {@link #NO_BASIS}.</li>
 * <li>Amount = basis x factor, rounded half-up to the rule's rounding unit.</li>
 * </ol>
 * The final settlement of a leaver ({@link #settlement}) pays the prorated 13th month of the termination year when the
 * rule says so: reference date = the last day, leavers prorated, by months when the rule does not prorate.
 */
public final class BonusRules {

    public static final String THIRTEENTH_MONTH = "THIRTEENTH_MONTH";
    public static final String TET_BONUS = "TET_BONUS";
    public static final Set<String> KINDS = Set.of(THIRTEENTH_MONTH, TET_BONUS);

    public static final String FIXED_AMOUNT = "FIXED_AMOUNT";
    public static final String BASE_SALARY = "BASE_SALARY";
    public static final String AVERAGE_BASE_SALARY = "AVERAGE_BASE_SALARY";
    public static final Set<String> BASES = Set.of(FIXED_AMOUNT, BASE_SALARY, AVERAGE_BASE_SALARY);

    public static final String EXCLUDED = "EXCLUDED";
    public static final String PRORATED_LEAVER = "PRORATED";
    public static final Set<String> LEAVER_POLICIES = Set.of(EXCLUDED, PRORATED_LEAVER);

    public static final String NONE = "NONE";
    public static final String MONTHS_WORKED = "MONTHS_WORKED";
    public static final String DAYS_WORKED = "DAYS_WORKED";
    public static final Set<String> PRORATIONS = Set.of(NONE, MONTHS_WORKED, DAYS_WORKED);

    /** Reasons. */
    public static final String ELIGIBLE = "ELIGIBLE";
    public static final String PRORATED = "PRORATED";
    public static final String NOT_EMPLOYED = "NOT_EMPLOYED";
    public static final String EXCLUDED_CATEGORY = "EXCLUDED_CATEGORY";
    public static final String EXCLUDED_CONTRACT = "EXCLUDED_CONTRACT";
    public static final String LEAVER = "LEAVER";
    public static final String SERVICE_TOO_SHORT = "SERVICE_TOO_SHORT";
    public static final String NO_BASIS = "NO_BASIS";

    /** The policy. */
    public record Rule(String kind, String basisKind, BigDecimal fixedAmount, BigDecimal multiplier,
            int minServiceMonths, Set<String> excludedWorkerCategories, Set<String> excludedContractTypes,
            String leaverPolicy, String prorationMethod, int monthMinDays, int roundingUnit, boolean settlementProrata) {

        public Rule {
            multiplier = multiplier == null ? BigDecimal.ONE : multiplier;
            excludedWorkerCategories = excludedWorkerCategories == null ? Set.of() : Set.copyOf(excludedWorkerCategories);
            excludedContractTypes = excludedContractTypes == null ? Set.of() : Set.copyOf(excludedContractTypes);
            roundingUnit = Math.max(1, roundingUnit);
        }
    }

    /** A base salary version; {@code validTo} exclusive, null = open. */
    public record Salary(LocalDate validFrom, LocalDate validTo, BigDecimal base) {
    }

    /** What the rule reads of an employment; {@code lastDay} null = still employed. */
    public record Facts(UUID employmentId, LocalDate hireDate, LocalDate lastDay, String workerCategoryCode,
            String contractTypeCode, List<Salary> salaries) {

        public Facts {
            salaries = salaries == null ? List.of() : List.copyOf(salaries);
        }
    }

    public record Result(boolean eligible, String reason, int serviceMonths, BigDecimal workedUnits,
            BigDecimal factor, BigDecimal basis, BigDecimal amount) {

        static Result no(String reason, int service) {
            return new Result(false, reason, service, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO);
        }
    }

    private BonusRules() {
    }

    /** The eligibility and amount of one employment for the bonus year and reference date. */
    public static Result evaluate(Rule rule, Facts f, int year, LocalDate referenceDate) {
        return evaluate(rule, f, year, referenceDate, false);
    }

    /** The prorated 13th month the final settlement pays (null when the rule does not pay one in settlements). */
    public static Result settlement(Rule rule, Facts f, LocalDate lastDay) {
        if (!rule.settlementProrata() || !THIRTEENTH_MONTH.equals(rule.kind()) || lastDay == null) {
            return null;
        }
        Facts leaver = new Facts(f.employmentId(), f.hireDate(), lastDay, f.workerCategoryCode(),
                f.contractTypeCode(), f.salaries());
        return evaluate(rule, leaver, lastDay.getYear(), lastDay.plusDays(1), true);
    }

    private static Result evaluate(Rule rule, Facts f, int year, LocalDate referenceDate, boolean forceProrated) {
        LocalDate yearStart = LocalDate.of(year, 1, 1);
        LocalDate yearEnd = LocalDate.of(year, 12, 31);
        LocalDate from = f.hireDate() == null || f.hireDate().isBefore(yearStart) ? yearStart : f.hireDate();
        LocalDate to = f.lastDay() == null || f.lastDay().isAfter(yearEnd) ? yearEnd : f.lastDay();
        boolean leaver = f.lastDay() != null && f.lastDay().isBefore(referenceDate);
        LocalDate serviceEnd = leaver ? f.lastDay().plusDays(1) : referenceDate;
        int service = f.hireDate() == null || !f.hireDate().isBefore(serviceEnd) ? 0
                : (int) Period.between(f.hireDate(), serviceEnd).toTotalMonths();
        if (from.isAfter(to)) {
            return Result.no(NOT_EMPLOYED, service);
        }
        if (f.workerCategoryCode() != null && rule.excludedWorkerCategories().contains(f.workerCategoryCode())) {
            return Result.no(EXCLUDED_CATEGORY, service);
        }
        if (f.contractTypeCode() != null && rule.excludedContractTypes().contains(f.contractTypeCode())) {
            return Result.no(EXCLUDED_CONTRACT, service);
        }
        if (leaver && !forceProrated && EXCLUDED.equals(rule.leaverPolicy())) {
            return Result.no(LEAVER, service);
        }
        if (service < rule.minServiceMonths()) {
            return Result.no(SERVICE_TOO_SHORT, service);
        }
        String method = rule.prorationMethod() == null ? NONE : rule.prorationMethod();
        if (NONE.equals(method) && leaver) {
            method = MONTHS_WORKED;
        }
        int months = monthsWorked(from, to, rule.monthMinDays());
        BigDecimal units;
        BigDecimal factor;
        switch (method) {
            case MONTHS_WORKED -> {
                units = BigDecimal.valueOf(months);
                factor = units.divide(BigDecimal.valueOf(12), 6, RoundingMode.HALF_UP);
            }
            case DAYS_WORKED -> {
                long days = ChronoUnit.DAYS.between(from, to) + 1;
                units = BigDecimal.valueOf(days);
                factor = units.divide(BigDecimal.valueOf(yearStart.lengthOfYear()), 6, RoundingMode.HALF_UP);
            }
            default -> {
                units = BigDecimal.valueOf(months);
                factor = BigDecimal.ONE;
            }
        }
        factor = factor.min(BigDecimal.ONE).setScale(6, RoundingMode.HALF_UP);
        BigDecimal basis = basis(rule, f, from, to, leaver ? f.lastDay() : referenceDate);
        if (basis == null || basis.signum() <= 0) {
            return new Result(false, NO_BASIS, service, units, factor, BigDecimal.ZERO, BigDecimal.ZERO);
        }
        BigDecimal unit = BigDecimal.valueOf(rule.roundingUnit());
        BigDecimal amount = basis.multiply(factor).divide(unit, 0, RoundingMode.HALF_UP).multiply(unit);
        boolean full = factor.compareTo(BigDecimal.ONE) == 0;
        return new Result(amount.signum() > 0, amount.signum() > 0 ? (full ? ELIGIBLE : PRORATED) : NO_BASIS,
                service, units, factor, basis.setScale(0, RoundingMode.HALF_UP), amount);
    }

    /** Months of {@code [from, to]} with at least {@code minDays} days (capped at the month's length). */
    static int monthsWorked(LocalDate from, LocalDate to, int minDays) {
        int n = 0;
        for (LocalDate m = from.withDayOfMonth(1); !m.isAfter(to); m = m.plusMonths(1)) {
            LocalDate start = from.isAfter(m) ? from : m;
            LocalDate monthEnd = m.withDayOfMonth(m.lengthOfMonth());
            LocalDate end = to.isBefore(monthEnd) ? to : monthEnd;
            long days = ChronoUnit.DAYS.between(start, end) + 1;
            if (days >= Math.min(Math.max(minDays, 1), m.lengthOfMonth())) {
                n++;
            }
        }
        return n;
    }

    private static BigDecimal basis(Rule rule, Facts f, LocalDate from, LocalDate to, LocalDate asOf) {
        BigDecimal base;
        switch (rule.basisKind()) {
            case FIXED_AMOUNT -> base = rule.fixedAmount();
            case BASE_SALARY -> base = salaryAt(f.salaries(), asOf.isAfter(to) ? to : asOf);
            case AVERAGE_BASE_SALARY -> {
                BigDecimal sum = BigDecimal.ZERO;
                int n = 0;
                for (LocalDate m = from.withDayOfMonth(1); !m.isAfter(to); m = m.plusMonths(1)) {
                    LocalDate monthEnd = m.withDayOfMonth(m.lengthOfMonth());
                    BigDecimal s = salaryAt(f.salaries(), to.isBefore(monthEnd) ? to : monthEnd);
                    if (s != null) {
                        sum = sum.add(s);
                        n++;
                    }
                }
                base = n == 0 ? null : sum.divide(BigDecimal.valueOf(n), 4, RoundingMode.HALF_UP);
            }
            default -> base = null;
        }
        return base == null ? null : base.multiply(rule.multiplier());
    }

    /** The base salary on a day: the version covering it, else the last one that started before it. */
    static BigDecimal salaryAt(List<Salary> salaries, LocalDate day) {
        BigDecimal last = null;
        for (Salary s : salaries) {
            if (s.validFrom() == null || s.base() == null || s.validFrom().isAfter(day)) {
                continue;
            }
            if (s.validTo() == null || s.validTo().isAfter(day)) {
                return s.base();
            }
            last = s.base();
        }
        return last;
    }
}

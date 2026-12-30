package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.formula.Band;
import vn.yourhrm.payroll.internal.domain.formula.EmployeeAttribute;
import vn.yourhrm.shared.expression.CompiledFormula;

/**
 * Everything the calculation kernel reads for one employment and one pay period (BR-PAY-072: the run snapshot; the
 * simulation builds the same input from the projections). Pure data: no store, no clock, no tenant. Amounts are
 * {@link BigDecimal}, dates are business dates, end dates of versions are exclusive unless stated.
 *
 * @param period      the pay period
 * @param employee    facts of the employment
 * @param salaries    the salary-record versions overlapping the period, oldest first
 * @param attendance  the Attendance Result lines of the employment (empty = no timesheet: full attendance assumed)
 * @param inputs      variable inputs of the period
 * @param components  every component the employee may be paid, by code (catalogue version in force + structure line)
 * @param legal       legal parameters by date (LPS, frozen per run)
 * @param lookups     lookup tables and pay scales by date
 * @param settings    tenant settings of the kernel
 * @param pit         the PIT context of the tax month (null = the only run of the month, the only employment)
 * @param deductions  loans, advances and deduction orders to recover from the net (BR-PAY-091..093); empty = none
 * @param adjustments lines computed outside the period and paid in it: retro deltas of earlier periods
 *                    (US-PAY-086) and final-settlement items (US-PAY-087); empty = none
 * @param interruptions contract suspensions and temporary transfers overlapping the period (US-PAY-053)
 */
public record CalcInput(Period period, Employee employee, List<SalaryTerms> salaries, List<AttendanceLine> attendance,
        List<VariableInput> inputs, Map<String, ComponentDef> components, LegalSource legal, LookupSource lookups,
        Settings settings, Pit pit, List<Deduction> deductions, List<Adjustment> adjustments,
        List<Interruption> interruptions) {

    public CalcInput {
        salaries = List.copyOf(salaries);
        attendance = List.copyOf(attendance);
        inputs = List.copyOf(inputs);
        components = Map.copyOf(components);
        lookups = lookups == null ? LookupSource.NONE : lookups;
        settings = settings == null ? Settings.DEFAULT : settings;
        pit = pit == null ? Pit.NONE : pit;
        deductions = deductions == null ? List.of() : List.copyOf(deductions);
        adjustments = adjustments == null ? List.of() : List.copyOf(adjustments);
        interruptions = interruptions == null ? List.of() : List.copyOf(interruptions);
    }

    public CalcInput(Period period, Employee employee, List<SalaryTerms> salaries, List<AttendanceLine> attendance,
            List<VariableInput> inputs, Map<String, ComponentDef> components, LegalSource legal, LookupSource lookups,
            Settings settings, Pit pit, List<Deduction> deductions, List<Adjustment> adjustments) {
        this(period, employee, salaries, attendance, inputs, components, legal, lookups, settings, pit, deductions,
                adjustments, null);
    }

    public CalcInput(Period period, Employee employee, List<SalaryTerms> salaries, List<AttendanceLine> attendance,
            List<VariableInput> inputs, Map<String, ComponentDef> components, LegalSource legal, LookupSource lookups,
            Settings settings, Pit pit, List<Deduction> deductions) {
        this(period, employee, salaries, attendance, inputs, components, legal, lookups, settings, pit, deductions,
                null, null);
    }

    public CalcInput(Period period, Employee employee, List<SalaryTerms> salaries, List<AttendanceLine> attendance,
            List<VariableInput> inputs, Map<String, ComponentDef> components, LegalSource legal, LookupSource lookups,
            Settings settings, Pit pit) {
        this(period, employee, salaries, attendance, inputs, components, legal, lookups, settings, pit, null);
    }

    public CalcInput(Period period, Employee employee, List<SalaryTerms> salaries, List<AttendanceLine> attendance,
            List<VariableInput> inputs, Map<String, ComponentDef> components, LegalSource legal, LookupSource lookups,
            Settings settings) {
        this(period, employee, salaries, attendance, inputs, components, legal, lookups, settings, null, null);
    }

    /** The same input with other deductions to recover (e.g. none for an off-cycle bonus run). */
    public CalcInput withDeductions(List<Deduction> other) {
        return new CalcInput(period, employee, salaries, attendance, inputs, components, legal, lookups, settings,
                pit, other, adjustments, interruptions);
    }

    /** The same input with other adjustment lines (retro deltas, final-settlement items). */
    public CalcInput withAdjustments(List<Adjustment> other) {
        return new CalcInput(period, employee, salaries, attendance, inputs, components, legal, lookups, settings,
                pit, deductions, other, interruptions);
    }

    /** The same input with other attendance lines and variable inputs (the retro recalculation, US-PAY-086). */
    public CalcInput withAttendanceAndInputs(List<AttendanceLine> att, List<VariableInput> vis) {
        return new CalcInput(period, employee, salaries, att, vis, components, legal, lookups, settings, pit,
                deductions, adjustments, interruptions);
    }

    /** The same input with other kernel settings (BR-PAY-021: an explicit net scope). */
    public CalcInput withSettings(Settings other) {
        return new CalcInput(period, employee, salaries, attendance, inputs, components, legal, lookups, other, pit,
                deductions, adjustments, interruptions);
    }

    /** The same input with other suspensions / transfers. */
    public CalcInput withInterruptions(List<Interruption> other) {
        return new CalcInput(period, employee, salaries, attendance, inputs, components, legal, lookups, settings,
                pit, deductions, adjustments, other);
    }

    /**
     * A contract suspension or a temporary transfer (US-PAY-053, decision P14-06; People's ContractChanged
     * SUSPENDED / RESUMED and TemporaryTransferChanged). On a working day of a SUSPENSION nothing of the monthly
     * salary is paid (without a timesheet: the {@code SUSPENSION_UNPAID} line; with one, T&amp;A counts no work) and
     * the day counts as a day without work for SI. On a working day of a TEMP_TRANSFER the {@code WAGE_PROTECTION}
     * line tops the monthly salary up to the previous wage until {@code protectedUntil}, afterwards to
     * {@code floorPct} % of it and, if {@code notBelowMinimum}, the regional minimum wage [verify-legal].
     *
     * @param kind           SUSPENSION or TEMP_TRANSFER
     * @param to             last day (inclusive), null = open
     * @param previousWage   TEMP_TRANSFER: the monthly salary before the transfer
     * @param protectedUntil TEMP_TRANSFER: last day paid at the previous wage (null = none)
     * @param floorPct       TEMP_TRANSFER: the new wage is at least this percent of the previous one (null = none)
     */
    public record Interruption(String kind, LocalDate from, LocalDate to, BigDecimal previousWage,
            LocalDate protectedUntil, BigDecimal floorPct, boolean notBelowMinimum) {

        public boolean covers(LocalDate d) {
            return !d.isBefore(from) && (to == null || !d.isAfter(to));
        }
    }

    /**
     * A line computed outside the period's own pipeline and paid in it (FULL pass only): a retro delta of an earlier
     * period per component (US-PAY-086: {@code detail} = {@code RETRO:yyyy-MM}) or a final-settlement item (US-PAY-087).
     * EARNING / ALLOWANCE add to the gross (and {@code taxable} to the PIT base), EMPLOYEE_CONTRIBUTION to the employee
     * insurance (deducted from the net and the PIT base), EMPLOYER_CONTRIBUTION to the employer cost, DEDUCTION to the
     * deductions, INFORMATION is shown only. Amounts are signed (a negative EARNING is a recovery).
     *
     * @param from    first day of the period the line belongs to (the origin period for retro)
     * @param to      last day of that period
     * @param taxable the PIT-taxable part of an EARNING / ALLOWANCE (null = the whole amount)
     * @param exempt  the PIT-exempt part (null = none)
     */
    public record Adjustment(String code, String name, String kind, String detail, LocalDate from, LocalDate to,
            BigDecimal amount, BigDecimal taxable, BigDecimal exempt) {
    }

    /**
     * A loan instalment, salary advance or deduction order to recover from the net pay after SI and PIT (US-PAY-089,
     * US-PAY-091/092; BR-PAY-091..093). The kernel recovers them in the tenant's priority order
     * ({@link Settings#deductionOrder}, then {@code priority}, then {@code ref}) as far as the net allows; damage
     * compensation never takes more than its cap (the legal {@code DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT} and the
     * order's own {@code capPct}, the lower one) of the net after SI and PIT. What is not recovered is reported in
     * {@link CalcResult.Recovery} and carried forward by the recording of the approved run.
     *
     * @param ref           the loan or deduction-order id (echoed in the result)
     * @param source        LOAN (loans and advances, {@code pay.loan}) or ORDER ({@code pay.deduction_order})
     * @param orderType     STATUTORY, COURT_ORDER, DAMAGE_COMPENSATION, ADVANCE, LOAN or OTHER
     * @param componentCode code of the DEDUCTION line
     * @param priority      order within the same type (lower first)
     * @param amount        the amount due this period, carried part included (FIXED); null for PERCENT
     * @param pct           percent of the net after SI and PIT due this period (PERCENT orders), null otherwise
     * @param carried       the carried part to add to a PERCENT amount (0 for FIXED: already in {@code amount})
     * @param capPct        the order's cap, percent of the net after SI and PIT (null = none)
     * @param remaining     what is left to recover in total (null = open-ended): never exceeded
     * @param settleOnExit  on the last pay of the employment (end date inside the period) the whole remaining balance
     *                      is due (loans and advances; BR-PAY-091 → final settlement)
     */
    public record Deduction(String ref, String source, String orderType, String componentCode, String name,
            int priority, BigDecimal amount, BigDecimal pct, BigDecimal carried, BigDecimal capPct,
            BigDecimal remaining, boolean settleOnExit) {

        public Deduction {
            carried = carried == null ? BigDecimal.ZERO : carried;
        }
    }

    /**
     * The PIT context of the tax month the run withholds in (BRD 04 §4.4). The tax month is the payment month or the
     * accrual month by run type (BR-PAY-052); each legal entity withholds on its own payments (BR-PAY-081).
     *
     * @param taxMonth      first day of the tax month, null = the month of the period end
     * @param prior         what earlier runs of the same tax month and legal entity already counted and withheld
     *                      (BR-PAY-052; pre-go-live months come from the opening balances, US-PAY-070)
     * @param shortContract no labour contract of at least 3 months: withheld per payment at the casual rate
     *                      (BR-PAY-054, US-PAY-072) instead of the progressive schedule
     * @param commitment    a valid 08/CK-TNCN of the tax year is on file (BR-PAY-055): no casual withholding
     * @param employments   employments of the person in the month (all legal entities)
     * @param familyClaims  of those, how many claim the family deduction ({@code PIT_FAMILY_DEDUCTION}, R2-16); with
     *                      more than one employment exactly one is expected
     */
    public record Pit(LocalDate taxMonth, Prior prior, boolean shortContract, boolean commitment, int employments,
            int familyClaims) {

        public static final Pit NONE = new Pit(null, Prior.NONE, false, false, 1, 1);

        public Pit {
            prior = prior == null ? Prior.NONE : prior;
        }
    }

    /**
     * Earlier runs of the tax month (same employment and legal entity): the month-cumulative PIT base (BR-PAY-052).
     *
     * @param taxable         taxable income already paid
     * @param insurance       employee compulsory insurance already deducted
     * @param otherDeductions PIT-deductible deductions already taken (voluntary pension, charity)
     * @param withheld        PIT already withheld
     * @param runs            number of earlier runs (0 = this is the first)
     */
    public record Prior(BigDecimal taxable, BigDecimal insurance, BigDecimal otherDeductions, BigDecimal withheld,
            int runs) {

        public static final Prior NONE = new Prior(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, 0);

        public Prior {
            taxable = taxable == null ? BigDecimal.ZERO : taxable;
            insurance = insurance == null ? BigDecimal.ZERO : insurance;
            otherDeductions = otherDeductions == null ? BigDecimal.ZERO : otherDeductions;
            withheld = withheld == null ? BigDecimal.ZERO : withheld;
        }
    }

    /**
     * @param start       first day (inclusive)
     * @param end         last day (inclusive)
     * @param stdDays     standard days of the period by the pay group's method (BR-PAY-009)
     * @param stdHours    standard hours of the period
     * @param workingDay  the legal entity's working days (Monday-Friday minus holidays, P7-01): splits the standard
     *                    days over segments when there is no timesheet
     * @param legalChanges days inside the period on which a legal parameter the kernel reads changes (a segment starts
     *                    there, BR-PAY-024)
     */
    public record Period(LocalDate start, LocalDate end, BigDecimal stdDays, BigDecimal stdHours,
            Predicate<LocalDate> workingDay, List<LocalDate> legalChanges) {

        public Period {
            legalChanges = legalChanges == null ? List.of() : List.copyOf(legalChanges);
        }
    }

    /**
     * @param endDate            termination date, inclusive; null = still employed
     * @param taxResidency       RESIDENT or NON_RESIDENT (null = RESIDENT)
     * @param pitMethod          PROGRESSIVE (null), FLAT_10, FLAT_20 or NONE (profile override)
     * @param dependants         dependants whose registration covers the tax month (BR-PAY-060, US-PAY-073)
     * @param familyDeduction    this employment claims the PIT family deduction (PIT_FAMILY_DEDUCTION primary)
     * @param insured            insurance types the employment participates in (SI, HI, UI, OA_OD)
     * @param minWageRegion      region of the workplace (I..IV), null when unknown
     * @param attributes         attributes formulas read through {@code EMP()}
     * @param tradeUnionMember   pays union dues (People special status UNION_MEMBER)
     * @param kpcd               KPCĐ applies to the legal entity (BR-PAY-046)
     * @param oaOdRatePct        the legal entity's decided TNLĐ-BNN rate in percent, null = standard (BR-PAY-045)
     */
    public record Employee(LocalDate hireDate, LocalDate endDate, String taxResidency, String pitMethod,
            int dependants, boolean familyDeduction, Set<String> insured, String minWageRegion,
            Map<EmployeeAttribute, Object> attributes, boolean tradeUnionMember, boolean kpcd,
            BigDecimal oaOdRatePct) {

        public Employee {
            insured = insured == null ? Set.of() : Set.copyOf(insured);
            attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        }
    }

    /**
     * One salary-record version (People, frozen for the run).
     *
     * @param validTo    exclusive, null = open
     * @param payBasis   GROSS or NET
     * @param salaryKind MONTHLY, DAILY, HOURLY or PIECE
     * @param base       contractual base salary (a gross amount)
     * @param agreedNet  agreed net for NET records
     * @param siSalary   declared SI salary (BR-PAY-042), null = base + SI allowances
     * @param probationPct probation pay percentage, null when not on probation pay
     */
    public record SalaryTerms(LocalDate validFrom, LocalDate validTo, String payBasis, String salaryKind,
            BigDecimal base, BigDecimal agreedNet, BigDecimal siSalary, BigDecimal probationPct,
            List<ContractAllowance> allowances) {

        public SalaryTerms {
            allowances = allowances == null ? List.of() : List.copyOf(allowances);
        }

        public boolean net() {
            return "NET".equals(payBasis);
        }

        public SalaryTerms withBase(BigDecimal newBase) {
            return new SalaryTerms(validFrom, validTo, payBasis, salaryKind, newBase, agreedNet, siSalary,
                    probationPct, allowances);
        }
    }

    public record ContractAllowance(String componentCode, BigDecimal amount, boolean inSiSalary) {
    }

    /**
     * One Attendance Result line (BRD 03 §7.3) of the employment.
     *
     * @param from            segment start of the line (inclusive)
     * @param to              segment end (inclusive)
     * @param precededByDayOt night OT preceded by day OT on the same day (OT_HOURS.*-N only)
     */
    public record AttendanceLine(LocalDate from, LocalDate to, String category, BigDecimal quantity,
            boolean precededByDayOt) {
    }

    /** A variable input: an amount (or qty x rate) of a component, placed by {@code effectiveDate} (null = end). */
    public record VariableInput(String componentCode, BigDecimal amount, LocalDate effectiveDate) {
    }

    /**
     * A payable component as resolved for the employee: the catalogue version in force (flags, rounding, method) and
     * the salary-structure line overrides (default amount, formula).
     */
    public record ComponentDef(String code, String name, ComponentType type, CalcMethod method,
            BigDecimal defaultAmount, CompiledFormula formula, TreatmentFlags flags, RoundingRule rounding,
            int calcOrder, boolean contractAllowance, boolean inStructure) {
    }

    /** Legal parameter values (LPS) as of a date. */
    @FunctionalInterface
    public interface LegalSource {
        Optional<Object> value(String key, LocalDate asOf);
    }

    /** Lookup tables, pay scales (P6-03) and band tables as of a date. */
    public interface LookupSource {
        Optional<Object> lookup(String table, List<String> keys, LocalDate asOf);

        List<Band> bands(String table, LocalDate asOf);

        LookupSource NONE = new LookupSource() {
            @Override
            public Optional<Object> lookup(String table, List<String> keys, LocalDate asOf) {
                return Optional.empty();
            }

            @Override
            public List<Band> bands(String table, LocalDate asOf) {
                return List.of();
            }
        };
    }

    /**
     * @param otMultiplierPct  the company's OT multipliers by base category (OT-WD, OT-RD, OT-PH), percent; never
     *                         below the legal floor (BR-PAY-025)
     * @param deductionOrder   the order in which deduction types are recovered when the net is not enough
     *                         (BR-PAY-093, configurable); a type not listed comes last
     * @param netPayRounding   rounding of a positive net pay (BR-PAY-012, US-PAY-013), e.g. HALF_UP to 1000 VND;
     *                         null = none. The difference is the {@code NET_ROUNDING} line.
     * @param netScope         the components a NET employee's agreed net guarantees (BR-PAY-021, Phase 2); null = the
     *                         fixed Phase 1 scope (R2-19: recurring components net, OT / variable inputs gross)
     */
    public record Settings(Map<String, BigDecimal> otMultiplierPct, List<String> deductionOrder,
            vn.yourhrm.payroll.internal.domain.component.RoundingRule netPayRounding, NetScope netScope) {

        public Settings(Map<String, BigDecimal> otMultiplierPct, List<String> deductionOrder,
                vn.yourhrm.payroll.internal.domain.component.RoundingRule netPayRounding) {
            this(otMultiplierPct, deductionOrder, netPayRounding, null);
        }

        /** The same settings with another net scope (BR-PAY-021). */
        public Settings withNetScope(NetScope scope) {
            return new Settings(otMultiplierPct, deductionOrder, netPayRounding, scope);
        }

        /** BR-PAY-093: statutory → court → (damage compensation, P12-02) → advance → loan → other. */
        public static final List<String> DEFAULT_DEDUCTION_ORDER = List.of("STATUTORY", "COURT_ORDER",
                "DAMAGE_COMPENSATION", "ADVANCE", "LOAN", "OTHER");

        public static final Settings DEFAULT = new Settings(Map.of());

        public Settings {
            otMultiplierPct = otMultiplierPct == null ? Map.of() : Map.copyOf(otMultiplierPct);
            deductionOrder = deductionOrder == null || deductionOrder.isEmpty() ? DEFAULT_DEDUCTION_ORDER
                    : List.copyOf(deductionOrder);
        }

        public Settings(Map<String, BigDecimal> otMultiplierPct) {
            this(otMultiplierPct, null, null, null);
        }

        public Settings(Map<String, BigDecimal> otMultiplierPct, List<String> deductionOrder) {
            this(otMultiplierPct, deductionOrder, null, null);
        }
    }

    /**
     * A configured net scope (BR-PAY-021, Phase 2): the agreed net of a NET employee guarantees the base salary plus
     * the components listed here (recurring allowances, and variable inputs such as a bonus agreed net); every other
     * earning is paid as gross on top. OT is always gross. Deductions are never in the scope.
     *
     * @param components component codes guaranteed net
     * @param source     where it came from: SALARY_RECORD (People's per-employee scope), PAY_GROUP or TENANT rule
     */
    public record NetScope(Set<String> components, String source) {

        public NetScope {
            components = components == null ? Set.of() : Set.copyOf(components);
        }

        public boolean includes(String code) {
            return components.contains(code);
        }
    }
}

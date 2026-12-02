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
 */
public record CalcInput(Period period, Employee employee, List<SalaryTerms> salaries, List<AttendanceLine> attendance,
        List<VariableInput> inputs, Map<String, ComponentDef> components, LegalSource legal, LookupSource lookups,
        Settings settings) {

    public CalcInput {
        salaries = List.copyOf(salaries);
        attendance = List.copyOf(attendance);
        inputs = List.copyOf(inputs);
        components = Map.copyOf(components);
        lookups = lookups == null ? LookupSource.NONE : lookups;
        settings = settings == null ? Settings.DEFAULT : settings;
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
     */
    public record Settings(Map<String, BigDecimal> otMultiplierPct) {

        public static final Settings DEFAULT = new Settings(Map.of());

        public Settings {
            otMultiplierPct = otMultiplierPct == null ? Map.of() : Map.copyOf(otMultiplierPct);
        }
    }
}

package vn.yourhrm.payroll.internal.application.calc;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.Assembled;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.Overrides;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.PitOptions;
import vn.yourhrm.payroll.internal.application.netscope.NetScopeService;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.AttendanceLine;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ContractAllowance;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.VariableInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernel;
import vn.yourhrm.payroll.internal.domain.paygroup.StdDayMethod;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.PeriodRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Calculates one employment for one pay period without a payroll run (US-PAY-043; a run is P1's only preview,
 * BR-PAY-073 subset runs are P2): the gross-to-net of the kernel on the employee's current data, optionally with
 * what-if salary terms, attendance quantities and variable inputs. Nothing is stored. Needs
 * {@code pay.simulation.run} on the employment's legal entity; outside the scope the employment looks unknown (404).
 * A calculation error (a missing legal parameter ...) is 422 with its code.
 */
@Service
public class SimulationService {

    /** What-if salary terms replacing the salary-record versions for the whole period. */
    public record SalaryOverride(String payBasis, String salaryKind, BigDecimal baseSalaryAmount,
            BigDecimal agreedNetAmount, BigDecimal siSalaryAmount, BigDecimal probationPct,
            List<AllowanceOverride> allowances) {
    }

    public record AllowanceOverride(String componentCode, BigDecimal amount, Boolean inSiSalary) {
    }

    /** A period-wide attendance quantity. */
    public record AttendanceOverride(String category, BigDecimal quantity, Boolean precededByDayOt) {
    }

    /**
     * @param attendance      replaces the Attendance Result when given
     * @param inputs          added to the period's variable inputs
     * @param ignoreTimesheet calculate as if attended in full (no Attendance Result)
     * @param asAdditionalPayment true: a payment on top of the approved runs of the tax month, so their income, SI and
     *                        PIT are combined (BR-PAY-052); false (default): the simulation stands in for the period's
     *                        REGULAR run, which is then left out of the month-cumulative base (FE-BUG-024)
     */
    public record Request(UUID employmentId, UUID payPeriodId, SalaryOverride salary,
            List<AttendanceOverride> attendance, List<VariableInput> inputs, Boolean ignoreTimesheet,
            Boolean asAdditionalPayment) {

        public Request(UUID employmentId, UUID payPeriodId, SalaryOverride salary,
                List<AttendanceOverride> attendance, List<VariableInput> inputs, Boolean ignoreTimesheet) {
            this(employmentId, payPeriodId, salary, attendance, inputs, ignoreTimesheet, null);
        }
    }

    /**
     * What earlier payments of the tax month brought into the PIT of the simulation (BR-PAY-052): their taxable
     * income, employee insurance, other deductions and PIT withheld; {@code runs} = 0 when nothing was combined.
     */
    public record PriorView(LocalDate taxMonth, boolean asAdditionalPayment, BigDecimal taxableIncome,
            BigDecimal employeeInsurance, BigDecimal otherDeductions, BigDecimal pitWithheld, int runs) {
    }

    public record PeriodView(UUID id, UUID payGroupId, LocalDate periodMonth, LocalDate periodStart,
            LocalDate periodEnd, String stdDayMethod) {
    }

    /** What the result was calculated from. */
    public record Sources(List<UUID> salaryRecordIds, UUID attendanceResultId, Integer attendanceResultVersion,
            List<String> notes) {
    }

    public record SimulationView(UUID employmentId, String employeeNo, String fullName, PeriodView period,
            BigDecimal stdDays, BigDecimal stdHours, Sources sources, PriorView prior, CalcResult result) {
    }

    private final ProjectionStore projections;
    private final PayGroupStore groups;
    private final CalcInputAssembler assembler;
    private final AuthorizationService authz;

    SimulationService(ProjectionStore projections, PayGroupStore groups, CalcInputAssembler assembler,
            AuthorizationService authz) {
        this.projections = projections;
        this.groups = groups;
        this.assembler = assembler;
        this.authz = authz;
    }

    @PayTransactional(readOnly = true)
    public SimulationView simulate(Request req) {
        if (req == null || req.employmentId() == null || req.payPeriodId() == null) {
            throw ApiException.unprocessable("employment-and-period-required", "The employment and the pay period"
                    + " are required");
        }
        ProfileRow profile = projections.profile(req.employmentId())
                .filter(p -> authz.can(PayrollPermissions.SIMULATION_RUN,
                        new AuthorizationTarget.LegalEntity(p.legalEntityId())))
                .orElseThrow(() -> ApiException.notFound("employment", req.employmentId()));
        PeriodRow period = groups.period(req.payPeriodId())
                .orElseThrow(() -> ApiException.notFound("pay period", req.payPeriodId()));
        Overrides overrides = new Overrides(salaries(req.salary(), period),
                req.attendance() == null ? null : req.attendance().stream()
                        .map(a -> new AttendanceLine(period.periodStart(), period.periodEnd(), a.category(),
                                a.quantity(), Boolean.TRUE.equals(a.precededByDayOt())))
                        .toList(),
                req.inputs(), Boolean.TRUE.equals(req.ignoreTimesheet()));
        boolean additional = Boolean.TRUE.equals(req.asAdditionalPayment());
        Assembled a = assembler.assemble(profile, period, overrides, additional ? PitOptions.SIMULATION
                : PitOptions.simulationReplacing(period.id()));
        CalcResult result = calculate(a);
        CalcInput.Pit pit = a.input().pit();
        CalcInput.Prior p = pit == null || pit.prior() == null ? CalcInput.Prior.NONE : pit.prior();
        PriorView prior = new PriorView(pit == null ? null : pit.taxMonth(), additional, p.taxable(), p.insurance(),
                p.otherDeductions(), p.withheld(), p.runs());
        return new SimulationView(profile.employmentId(), profile.employeeNo(), profile.fullName(),
                new PeriodView(period.id(), period.payGroupId(), period.periodMonth(), period.periodStart(),
                        period.periodEnd(), period.stdDayMethod().name()),
                a.input().period().stdDays(), a.input().period().stdHours(),
                new Sources(a.salaryRecordIds(), a.attResultId(), a.attResultVersion(), a.notes()), prior, result);
    }

    /**
     * The monthly gross base that yields {@code agreedNet} for the employment in the month of {@code asOf}
     * (BR-PPL-041 / BR-PAY-020, People's {@code GrossUpSimulator}): a full month, no timesheet, the employee's
     * insurance, residency and dependants as Payroll knows them. Empty when it cannot be calculated.
     */
    @PayTransactional(readOnly = true)
    public Optional<BigDecimal> grossForNet(UUID employmentId, BigDecimal agreedNet, LocalDate asOf) {
        return grossForNet(employmentId, agreedNet, null, asOf);
    }

    /**
     * As {@link #grossForNet(UUID, BigDecimal, LocalDate)} with People's per-employee net scope (BR-PAY-021):
     * {@code netGuaranteedScope} empty or null = the scope Payroll resolves (rule or the fixed Phase 1 one).
     */
    @PayTransactional(readOnly = true)
    public Optional<BigDecimal> grossForNet(UUID employmentId, BigDecimal agreedNet, List<String> netGuaranteedScope,
            LocalDate asOf) {
        if (agreedNet == null || agreedNet.signum() <= 0 || asOf == null) {
            return Optional.empty();
        }
        Optional<ProfileRow> known = projections.profile(employmentId);
        if (known.isEmpty()) {
            return Optional.empty();
        }
        ProfileRow p = known.get();
        PeriodRow period = groups.periodOf(employmentId, asOf).orElseGet(() -> monthOf(asOf));
        // a full month: employed from before the period to after it
        ProfileRow fullMonth = new ProfileRow(p.employmentId(), p.personId(), p.legalEntityId(), p.orgUnitId(),
                p.employeeNo(), p.fullName(), p.status(), period.periodStart(), null, p.workerCategoryCode(),
                p.contractTypeCode(), "NET", p.taxResidency(), p.taxResidencyFrom(), p.tradeUnionMember(),
                p.primaryPurposesJson());
        SalaryTerms net = new SalaryTerms(period.periodStart(), null, "NET", "MONTHLY", agreedNet, agreedNet, null,
                null, List.of());
        try {
            Assembled a = assembler.assemble(fullMonth, period, new Overrides(List.of(net), null, List.of(), true));
            CalcInput.NetScope explicit = NetScopeService.explicit(netGuaranteedScope);
            CalcResult r = PayrollKernel.calculate(explicit == null ? a.input()
                    : a.input().withSettings(a.input().settings().withNetScope(explicit)));
            return r.grossedUp() == null ? Optional.empty() : Optional.of(r.grossedUp().base());
        } catch (CalcError | ApiException e) {
            return Optional.empty();
        }
    }

    private static CalcResult calculate(Assembled a) {
        try {
            return PayrollKernel.calculate(a.input());
        } catch (CalcError e) {
            throw ApiException.unprocessable(e.code(), e.getMessage());
        }
    }

    private static List<SalaryTerms> salaries(SalaryOverride o, PeriodRow period) {
        if (o == null) {
            return null;
        }
        String basis = o.payBasis() == null ? "GROSS" : o.payBasis().strip().toUpperCase(java.util.Locale.ROOT);
        if (!"GROSS".equals(basis) && !"NET".equals(basis)) {
            throw ApiException.unprocessable("invalid-pay-basis", "The pay basis is GROSS or NET");
        }
        BigDecimal base = o.baseSalaryAmount() != null ? o.baseSalaryAmount() : o.agreedNetAmount();
        if (base == null || base.signum() < 0 || "NET".equals(basis) && (o.agreedNetAmount() == null
                || o.agreedNetAmount().signum() <= 0)) {
            throw ApiException.unprocessable("invalid-salary", "A GROSS salary needs a base amount, a NET salary an"
                    + " agreed net amount");
        }
        return List.of(new SalaryTerms(period.periodStart(), null, basis,
                o.salaryKind() == null ? "MONTHLY" : o.salaryKind(), base, o.agreedNetAmount(), o.siSalaryAmount(),
                o.probationPct(), o.allowances() == null ? List.of() : o.allowances().stream()
                        .map(x -> new ContractAllowance(x.componentCode(), x.amount(),
                                Boolean.TRUE.equals(x.inSiSalary())))
                        .collect(java.util.stream.Collectors.toCollection(ArrayList::new))));
    }

    /** A calendar month with its Monday-Friday days as standard days, for an employment without a pay group. */
    private static PeriodRow monthOf(LocalDate asOf) {
        LocalDate start = asOf.withDayOfMonth(1);
        LocalDate end = asOf.withDayOfMonth(asOf.lengthOfMonth());
        long days = start.datesUntil(end.plusDays(1))
                .filter(d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY).count();
        return new PeriodRow(null, null, null, start, start, end, null, null, null, null, null,
                StdDayMethod.FIXED_DAYS, BigDecimal.valueOf(days), "OPEN");
    }
}

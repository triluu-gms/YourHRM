package vn.yourhrm.payroll.internal.application.estimate;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.MinWageRegions;
import vn.yourhrm.payroll.api.PayCostEstimates;
import vn.yourhrm.payroll.internal.application.run.RunCalculator;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ContractAllowance;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernel;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The pay cost estimate (BR-PAY-124, IF-PAY-P-15; Phase 2, always on R2-18): a hypothetical employee for one full
 * month of {@code asOf}, without timesheet, through the same kernel as the runs ({@link PayrollKernel}), with the
 * legal values in force (LPS, legal-entity overrides). GROSS gives the net; NET is grossed up (fixed Phase 1 net scope,
 * R2-19). Nothing is read from or written to employee data, nothing is stored. Every statutory value comes from LPS:
 * a missing one is 422 {@code legal-parameter-missing}.
 */
@Service
public class CostEstimateService implements PayCostEstimates {

    static final BigDecimal MAX_AMOUNT = new BigDecimal("100000000000"); // 100 billion VND a month: input guard

    private final ObjectProvider<LegalParameters> legalParameters;
    private final ObjectProvider<MinWageRegions> regions;
    private final BusinessClock clock;

    public CostEstimateService(ObjectProvider<LegalParameters> legalParameters,
            ObjectProvider<MinWageRegions> regions, BusinessClock clock) {
        this.legalParameters = legalParameters;
        this.regions = regions;
        this.clock = clock;
    }

    @Override
    public Estimate estimate(Request req) {
        if (req == null) {
            throw invalid("The request is required");
        }
        String basis = req.basis() == null ? "GROSS" : req.basis().strip().toUpperCase(Locale.ROOT);
        if (!"GROSS".equals(basis) && !"NET".equals(basis)) {
            throw invalid("The basis is GROSS or NET");
        }
        BigDecimal amount = req.amount();
        if (amount == null || amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw invalid("The amount is a positive monthly VND amount up to " + MAX_AMOUNT.toPlainString());
        }
        String residency = req.taxResidency() == null ? "RESIDENT"
                : req.taxResidency().strip().toUpperCase(Locale.ROOT);
        if (!"RESIDENT".equals(residency) && !"NON_RESIDENT".equals(residency)) {
            throw invalid("The tax residency is RESIDENT or NON_RESIDENT");
        }
        int dependants = req.dependants() == null ? 0 : req.dependants();
        if (dependants < 0 || dependants > 30) {
            throw invalid("The number of dependants is between 0 and 30");
        }
        LocalDate asOf = req.asOf() == null ? clock.today() : req.asOf();
        LocalDate start = asOf.withDayOfMonth(1);
        LocalDate end = asOf.withDayOfMonth(asOf.lengthOfMonth());
        UUID le = req.legalEntityId();
        String region = region(req, end);

        List<ContractAllowance> allowances = new ArrayList<>();
        Map<String, ComponentDef> components = new LinkedHashMap<>();
        if (req.allowances() != null) {
            for (Allowance a : req.allowances()) {
                if (a == null || a.amount() == null || a.amount().signum() < 0 || a.code() == null
                        || a.code().isBlank()) {
                    throw invalid("An allowance needs a code and a non-negative amount");
                }
                String code = a.code().strip().toUpperCase(Locale.ROOT);
                allowances.add(new ContractAllowance(code, a.amount(), a.inSiSalary()));
                components.put(code, new ComponentDef(code, code, ComponentType.ALLOWANCE, CalcMethod.FIXED, null,
                        null, TreatmentFlags.DEFAULT, RoundingRule.DEFAULT, 10, true, false));
            }
        }
        if (req.siSalary() != null && req.siSalary().signum() < 0) {
            throw invalid("The declared SI salary is not negative");
        }
        SalaryTerms terms = new SalaryTerms(start.minusYears(1), null, basis, "MONTHLY", amount,
                "NET".equals(basis) ? amount : null, req.siSalary(), null, allowances);

        long working = start.datesUntil(end.plusDays(1)).filter(CostEstimateService::weekday).count();
        BigDecimal std = BigDecimal.valueOf(working);
        CalcInput.Period period = new CalcInput.Period(start, end, std, std.multiply(BigDecimal.valueOf(8)),
                CostEstimateService::weekday, List.of());
        boolean insured = req.insured() == null || req.insured();
        CalcInput.Employee employee = new CalcInput.Employee(start.minusYears(1), null, residency, null, dependants,
                true, insured ? Set.of("SI", "HI", "UI", "OA_OD") : Set.of(), region, Map.of(), false,
                req.tradeUnion() == null || req.tradeUnion(), null);

        LegalParameters lp = legalParameters.getIfAvailable();
        Map<String, Optional<LegalParameters.Value>> cache = new HashMap<>();
        java.util.function.BiFunction<String, LocalDate, Optional<LegalParameters.Value>> value = (key, d) ->
                cache.computeIfAbsent(key + "|" + d, k -> lp == null ? Optional.empty()
                        : lp.value(key, new LegalParameters.Scope(le, null), d));
        CalcInput in = new CalcInput(period, employee, List.of(terms), List.of(), List.of(), components,
                (key, d) -> value.apply(key, d).map(LegalParameters.Value::value), null, null);
        CalcResult r;
        try {
            r = PayrollKernel.calculate(in);
        } catch (CalcError e) {
            throw ApiException.unprocessable(e.code(), e.getMessage());
        }
        BigDecimal kpcd = sum(r, KernelCodes.TU_ER);
        CalcResult.Totals t = r.totals();
        Optional<LegalParameters.Value> pack = value.apply(PayrollLegalKeys.PIT_BRACKETS, end);
        List<Line> lines = r.lines().stream()
                .filter(l -> !"INFORMATION".equals(l.kind()) || KernelCodes.PIT_EMPLOYER_BORNE.equals(l.code()))
                .map(l -> new Line(l.code(), l.name(), l.kind(), l.amount())).toList();
        List<String> warnings = r.exceptions().stream().map(x -> x.code() + ": " + x.message()).toList();
        return new Estimate(basis, t.gross(), t.net(), t.employeeInsurance(), t.pit(),
                t.employerInsurance().subtract(kpcd), kpcd, t.gross().add(t.employerInsurance()),
                r.grossedUp() == null ? BigDecimal.ZERO : r.grossedUp().employerPit(), region, end,
                pack.map(LegalParameters.Value::packId).orElse(null),
                pack.map(LegalParameters.Value::packVersion).orElse(0L), RunCalculator.CODE_VERSION, lines, warnings);
    }

    private String region(Request req, LocalDate asOf) {
        if (req.region() != null && !req.region().isBlank()) {
            String r = req.region().strip().toUpperCase(Locale.ROOT);
            if (!Set.of("I", "II", "III", "IV").contains(r)) {
                throw invalid("The minimum-wage region is I, II, III or IV");
            }
            return r;
        }
        MinWageRegions api = regions.getIfAvailable();
        Optional<MinWageRegions.Resolution> res = Optional.empty();
        if (api != null && req.locationId() != null) {
            res = api.forLocation(req.locationId(), asOf);
        }
        if (api != null && (res.isEmpty() || res.get().region() == null) && req.legalEntityId() != null) {
            res = api.forLegalEntity(req.legalEntityId(), asOf);
        }
        return res.map(MinWageRegions.Resolution::region).map(Enum::name).orElseThrow(() ->
                ApiException.unprocessable("region-unknown", "The minimum-wage region is needed (the UI cap): give"
                        + " the region, or a location / legal entity whose region Core knows"));
    }

    private static boolean weekday(LocalDate d) {
        return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY;
    }

    private static BigDecimal sum(CalcResult r, String code) {
        return r.lines().stream().filter(l -> l.code().equals(code)).map(CalcResult.Line::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static ApiException invalid(String message) {
        return ApiException.unprocessable("invalid-estimate-request", message);
    }
}

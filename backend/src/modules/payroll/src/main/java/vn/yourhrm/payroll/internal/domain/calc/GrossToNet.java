package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ContractAllowance;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.VariableInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.GrossUp;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Line;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Totals;
import vn.yourhrm.payroll.internal.domain.calc.LegalReader.Bracket;
import vn.yourhrm.payroll.internal.domain.calc.Segmenter.Slice;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.GrossNetScope;
import vn.yourhrm.payroll.internal.domain.component.NonProratedRule;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.component.ProrationBasis;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.formula.ComponentGraph;
import vn.yourhrm.payroll.internal.domain.formula.PayrollFunctions;
import vn.yourhrm.payroll.internal.domain.pit.PitCapKeys;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption;
import vn.yourhrm.payroll.internal.domain.pit.PitSplitter;
import vn.yourhrm.shared.expression.Dependency;
import vn.yourhrm.shared.expression.EvaluationException;

/**
 * One gross-to-net pass (US-PAY-043, standard element order): per segment the base salary for the days worked, the pay
 * of paid leave and holidays, the components (contract allowances, structure lines, formulas in DAG order, variable
 * inputs), overtime and night pay; then for the period the employee and employer insurance, the taxable and assessable
 * income, PIT, the deductions and the net.
 *
 * <ul>
 * <li><b>Proration</b> (BR-PAY-022/023, US-PAY-044/045): a prorated component pays its monthly amount x days worked /
 * standard days (CALENDAR_DAYS: x employed calendar days / period calendar days). Its leave-day part is paid through
 * {@code LEAVE_PAY} when the component is flagged {@code is_leave_pay_basis}, otherwise not at all. A non-prorated
 * component follows its rule when the employee was not employed for the whole period: FULL pays it, NONE pays nothing,
 * THRESHOLD pays it when the paid days reach the threshold. Unpaid days, absences and suspension reduce the paid
 * days (information line {@code UNPAID_DEDUCTION}); SI-paid leave is never paid by the employer (BR-PAY-030).</li>
 * <li><b>Leave pay</b> (BR-PAY-031, US-PAY-050): paid leave and holidays x (base + leave-pay-basis components) /
 * standard days.</li>
 * <li><b>Overtime</b> (BR-PAY-025/026, US-PAY-047/048): hourly rate = (base + OT-rate-basis components) / standard
 * hours; multiplier = the company's, never below the legal floor of the category; night OT adds the night premium and
 * the extra premium on the day pay of the same day (ND 145/2020 art. 57): the OT pay of a rest day or holiday, or of a
 * working day after day OT, else the normal pay. Everything above the normal hourly pay is PIT-exempt;
 * the night premium of normal hours is exempt as a whole.</li>
 * <li><b>Insurance</b> (§4.3 minimal kernel): the declared SI salary of the last segment (BR-PAY-042: never prorated),
 * capped per type (SI/HI x reference level, UI x regional minimum wage), at the LPS rates of the types the employment
 * participates in; none when the non-work days reach the exemption threshold (VN-18).</li>
 * <li><b>PIT</b> (BRD 04 §4.4, US-PAY-068..073): residents progressive on the month-cumulative assessable income
 * (taxable - employee insurance - PIT-deductible deductions - family deduction once, on the PIT-primary employment)
 * less what earlier runs of the tax month withheld; non-residents flat on the month's taxable income; employments
 * without a labour contract of 3 months or more at the casual rate per payment unless a 08/CK-TNCN is on file;
 * FLAT_10 / FLAT_20 / NONE overrides of the profile.</li>
 * </ul>
 * Amounts are computed unrounded and rounded per line by the component's rounding rule; totals add rounded lines.
 */
final class GrossToNet {

    enum Mode {
        /** Every line. */
        FULL,
        /** Only the net-guaranteed package of a NET employee (no OT, variable inputs, deductions): the gross-up probe. */
        NET_SCOPE
    }

    private static final int SCALE = Segmenter.SCALE;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final List<String> INSURANCE_TYPES = List.of("SI", "HI", "UI");

    private final CalcInput in;
    private final List<SalaryTerms> salaries;
    private final Mode mode;
    private final LegalReader legal;
    private BigDecimal employerBornePit;

    private final List<Line> lines = new ArrayList<>();
    private final List<CalcResult.Contribution> contributions = new ArrayList<>();
    private final List<CalcResult.Exception> exceptions = new ArrayList<>();
    private final Set<String> warned = new LinkedHashSet<>();

    GrossToNet(CalcInput in, List<SalaryTerms> salaries, Mode mode) {
        this.in = in;
        this.salaries = salaries;
        this.mode = mode;
        this.legal = new LegalReader(in.legal());
    }

    GrossToNet employerBornePit(BigDecimal pit) {
        this.employerBornePit = pit;
        return this;
    }

    /** The outcome of the pass. */
    record Pass(List<CalcResult.Segment> segments, List<Line> lines, Totals totals,
            List<CalcResult.Exception> exceptions, BigDecimal netScopeTarget, BigDecimal netScopeShortfall,
            List<CalcResult.Contribution> contributions, CalcResult.Pit pit, List<CalcResult.Recovery> recoveries) {

        CalcResult result(GrossUp grossUp, List<CalcResult.Exception> ex) {
            return new CalcResult(segments, lines, totals, grossUp, contributions, ex, pit, recoveries);
        }
    }

    Pass run() {
        CalcInput.Employee emp = in.employee();
        List<Slice> slices = Segmenter.split(in.period(), emp.hireDate(), emp.endDate(), salaries, in.attendance());
        BigDecimal std = in.period().stdDays();
        if (std == null || std.signum() <= 0) {
            throw new CalcError("std-days-missing", "The period has no standard days");
        }
        if (slices.isEmpty()) {
            warn("not-employed-in-period", "WARNING", "The employment does not cover the period");
            Totals zero = new Totals(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
            return new Pass(List.of(), List.of(), zero, exceptions, BigDecimal.ZERO, BigDecimal.ZERO, List.of(),
                    null, List.of());
        }
        long employedCalendar = slices.stream().mapToLong(Slice::calendarDays).sum();
        long periodCalendar = ChronoUnit.DAYS.between(in.period().start(), in.period().end()) + 1;
        BigDecimal totalPaid = slices.stream().map(Slice::paidDays).reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean partial = employedCalendar < periodCalendar;

        // per segment: earnings
        BigDecimal netScopeTarget = BigDecimal.ZERO;
        BigDecimal netScopeBaseEarnings = BigDecimal.ZERO;
        List<CalcResult.Segment> segments = new ArrayList<>();
        Map<String, BigDecimal> exemptByComponent = new LinkedHashMap<>();
        for (Slice s : slices) {
            SegmentRun seg = new SegmentRun(s, std, employedCalendar, periodCalendar, totalPaid, partial);
            seg.run();
            segments.add(new CalcResult.Segment(s.from(), s.to(), s.salary() == null ? null : s.salary().payBasis(),
                    seg.baseMonthly, s.paidDays(), s.workedDays(), s.leaveDays(), s.unpaidDays(), s.siLeaveDays(),
                    s.stdDays(), s.reasons()));
            if (s.salary() != null && s.salary().net()) {
                netScopeTarget = netScopeTarget.add(probation(s.salary(), s.salary().agreedNet())
                        .multiply(s.paidDays()).divide(std, SCALE, RoundingMode.HALF_UP));
            }
            netScopeBaseEarnings = netScopeBaseEarnings.add(seg.baseEarnings);
        }
        if (mode == Mode.FULL && !in.interruptions().isEmpty()) {
            interruptions(slices); // US-PAY-053
        }
        applyPartialExemptions();
        if (mode == Mode.FULL) {
            minimumWage(slices, std);
            // US-PAY-086/087: retro deltas and settlement items paid in this period
            for (CalcInput.Adjustment a : in.adjustments()) {
                if (!a.kind().endsWith("_CONTRIBUTION")) {
                    add(adjustment(a, slices));
                }
            }
        }

        BigDecimal gross = sum(List.of("EARNING", "ALLOWANCE"));
        BigDecimal taxable = lines.stream().filter(l -> l.taxable() != null).map(Line::taxable)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // insurance (period level, last segment's declared SI salary)
        Slice lastSlice = slices.getLast();
        LocalDate first = slices.getFirst().from();
        LocalDate last = lastSlice.to();
        BigDecimal[] ins = insurance(slices, lastSlice, first, last);
        BigDecimal eeIns = ins[0];
        BigDecimal erIns = ins[1];
        if (mode == Mode.FULL) {
            for (CalcInput.Adjustment a : in.adjustments()) {
                if ("EMPLOYEE_CONTRIBUTION".equals(a.kind())) {
                    add(adjustment(a, slices));
                    eeIns = eeIns.add(a.amount());
                } else if ("EMPLOYER_CONTRIBUTION".equals(a.kind())) {
                    add(adjustment(a, slices));
                    erIns = erIns.add(a.amount());
                }
            }
        }

        // PIT
        BigDecimal exemptIncome = lines.stream().filter(l -> l.exempt() != null).map(Line::exempt)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        CalcResult.Pit pitDetail = pit(taxable, exemptIncome, eeIns, first, last);
        BigDecimal familyDeduction = pitDetail.selfDeduction().add(pitDetail.dependantDeduction());
        BigDecimal assessable = pitDetail.assessable();
        BigDecimal tax = pitDetail.amount();
        if (employerBornePit != null && employerBornePit.signum() > 0) {
            add(new Line(KernelCodes.PIT_EMPLOYER_BORNE, "Thuế TNCN người sử dụng lao động chịu", "INFORMATION",
                    "NET", first, last, null, null, employerBornePit, employerBornePit, null, null));
        }

        // loans, advances and deduction orders from what is left of the net (BR-PAY-091..093)
        List<CalcResult.Recovery> recoveries = List.of();
        if (mode == Mode.FULL && !in.deductions().isEmpty()) {
            BigDecimal afterSiPit = gross.subtract(eeIns).subtract(tax);
            DeductionStep.Outcome o = DeductionStep.apply(in, legal, afterSiPit,
                    afterSiPit.subtract(sum(List.of("DEDUCTION"))), first, last);
            o.lines().forEach(this::add);
            exceptions.addAll(o.exceptions());
            recoveries = o.recoveries();
        }

        BigDecimal deductions = sum(List.of("DEDUCTION"));
        BigDecimal net = gross.subtract(eeIns).subtract(tax).subtract(deductions);
        // US-PAY-013: net pay rounding (FULL pass only, positive net); the difference is an information line
        BigDecimal paid = net;
        if (mode == Mode.FULL && in.settings().netPayRounding() != null && net.signum() > 0) {
            paid = in.settings().netPayRounding().apply(net);
            BigDecimal diff = paid.subtract(net);
            if (diff.signum() != 0) {
                add(new Line(KernelCodes.NET_ROUNDING, "Làm tròn thực lĩnh", "INFORMATION", "NET", first, last,
                        null, null, diff, diff, null, null));
            }
        }
        add(new Line(KernelCodes.NET_PAY, "Thực lĩnh", "NET", null, first, last, null, null, net, paid, null, null));
        Totals totals = new Totals(gross, eeIns, erIns, taxable, familyDeduction, assessable, tax, deductions, paid);
        BigDecimal nonBaseScope = gross.subtract(netScopeBaseEarnings);
        BigDecimal shortfall = netScopeTarget.subtract(net.subtract(nonBaseScope));
        return new Pass(segments, List.copyOf(lines), totals, List.copyOf(exceptions), netScopeTarget, shortfall,
                List.copyOf(contributions), pitDetail, recoveries);
    }

    // =================================================================================================== segment

    /** The earnings of one segment, in pipeline order. */
    private final class SegmentRun {

        final Slice s;
        final BigDecimal std;
        final long employedCalendar;
        final long periodCalendar;
        final BigDecimal totalPaid;
        final boolean partial;
        final Map<String, BigDecimal> elements = new HashMap<>();
        BigDecimal baseMonthly = BigDecimal.ZERO;
        BigDecimal baseEarnings = BigDecimal.ZERO;

        SegmentRun(Slice s, BigDecimal std, long employedCalendar, long periodCalendar, BigDecimal totalPaid,
                boolean partial) {
            this.s = s;
            this.std = std;
            this.employedCalendar = employedCalendar;
            this.periodCalendar = periodCalendar;
            this.totalPaid = totalPaid;
            this.partial = partial;
        }

        void run() {
            SalaryTerms terms = s.salary();
            if (terms == null) {
                warn("no-salary-record", "WARNING", "No salary record covers " + s.from() + " - " + s.to());
            } else {
                baseMonthly = probation(terms, monthly(terms));
            }
            // monthly amounts of fixed-amount components in force in the segment (allowances, FIXED structure lines)
            Map<String, BigDecimal> monthly = new LinkedHashMap<>();
            if (terms != null) {
                for (ContractAllowance a : terms.allowances()) {
                    monthly.merge(a.componentCode(), a.amount() == null ? BigDecimal.ZERO : a.amount(),
                            BigDecimal::add);
                }
            }
            for (ComponentDef d : in.components().values()) {
                if (d.inStructure() && !monthly.containsKey(d.code()) && d.formula() == null
                        && (d.method() == CalcMethod.FIXED || d.method() == CalcMethod.ATTENDANCE)
                        && d.defaultAmount() != null) {
                    monthly.put(d.code(), d.defaultAmount());
                }
            }

            // base salary and leave pay
            BigDecimal dayRate = baseMonthly.divide(std, SCALE, RoundingMode.HALF_UP);
            BigDecimal base = dayRate.multiply(s.workedDays());
            earning(KernelCodes.BASE_SALARY, "Lương cơ bản theo ngày công", "EARNING", null, s.workedDays(), dayRate,
                    base, RoundingRule.DEFAULT);
            BigDecimal leaveBasis = baseMonthly;
            for (Map.Entry<String, BigDecimal> e : monthly.entrySet()) {
                if (flags(e.getKey()).bases().leavePay()) {
                    leaveBasis = leaveBasis.add(e.getValue());
                }
            }
            BigDecimal leaveRate = leaveBasis.divide(std, SCALE, RoundingMode.HALF_UP);
            if (s.leaveDays().signum() != 0) {
                earning(KernelCodes.LEAVE_PAY, "Lương ngày nghỉ phép, lễ", "EARNING", null, s.leaveDays(), leaveRate,
                        leaveRate.multiply(s.leaveDays()), RoundingRule.DEFAULT);
            }
            if (s.unpaidDays().signum() != 0) {
                BigDecimal off = dayRate.multiply(s.unpaidDays());
                info(KernelCodes.UNPAID_DEDUCTION, "Giảm trừ ngày không lương, vắng", null, s.unpaidDays(), dayRate,
                        off);
            }
            if (s.siLeaveDays().signum() != 0) {
                info(KernelCodes.SI_LEAVE_DAYS, "Ngày nghỉ hưởng BHXH (BHXH chi trả)", null, s.siLeaveDays(), null,
                        BigDecimal.ZERO);
            }
            baseEarnings = rounded(base).add(rounded(leaveRate.multiply(s.leaveDays())));

            // components in DAG order
            Set<String> codes = new LinkedHashSet<>(monthly.keySet());
            for (ComponentDef d : in.components().values()) {
                if (d.inStructure() && !KernelCodes.isKernel(d.code())) {
                    codes.add(d.code());
                }
            }
            for (VariableInput v : inputsIn()) {
                codes.add(v.componentCode());
            }
            for (String code : order(codes)) {
                component(code, monthly.get(code));
            }

            // overtime and night pay
            BigDecimal otBasis = baseMonthly;
            for (Map.Entry<String, BigDecimal> e : monthly.entrySet()) {
                if (flags(e.getKey()).bases().otRate()) {
                    otBasis = otBasis.add(e.getValue());
                }
            }
            overtime(otBasis);
        }

        private void component(String code, BigDecimal monthlyAmount) {
            ComponentDef d = in.components().get(code);
            if (d == null) {
                warn("unknown-component:" + code, "WARNING", "Component " + code + " is not in the catalogue in force;"
                        + " it is paid as a taxable, prorated allowance");
                d = new ComponentDef(code, code, ComponentType.ALLOWANCE, CalcMethod.FIXED, null, null,
                        TreatmentFlags.DEFAULT, RoundingRule.DEFAULT, 0, true, false);
            }
            boolean variable = d.method() == CalcMethod.MANUAL || d.method() == CalcMethod.IMPORT;
            if (mode == Mode.NET_SCOPE && !inNetScope(d, variable)) {
                return;
            }
            BigDecimal amount;
            BigDecimal qty = null;
            BigDecimal rate = null;
            if (d.formula() != null) {
                amount = evaluate(d);
            } else if (variable || monthlyAmount == null) {
                amount = inputSum(code);
                if (monthlyAmount != null) {
                    amount = amount.add(prorate(d, monthlyAmount));
                }
            } else {
                amount = prorate(d, monthlyAmount);
                if (d.flags().proration().prorated()) {
                    qty = d.flags().proration().basis() == ProrationBasis.CALENDAR_DAYS
                            ? BigDecimal.valueOf(s.calendarDays()) : s.workedDays();
                    rate = monthlyAmount;
                }
                amount = amount.add(inputSum(code));
            }
            elements.put(d.code(), amount);
            if (amount.signum() == 0) {
                return;
            }
            String kind = switch (d.type()) {
                case EARNING -> "EARNING";
                case ALLOWANCE -> "ALLOWANCE";
                case DEDUCTION -> "DEDUCTION";
                case EMPLOYER_CONTRIBUTION -> "EMPLOYER_CONTRIBUTION";
                case INFORMATION -> "INFORMATION";
            };
            BigDecimal r = d.rounding().apply(amount);
            boolean earning = "EARNING".equals(kind) || "ALLOWANCE".equals(kind);
            BigDecimal taxable = null;
            BigDecimal exempt = null;
            if (earning) {
                PitTreatment t = d.flags().pit().treatment();
                taxable = t == PitTreatment.EXEMPT ? BigDecimal.ZERO : r;
                exempt = r.subtract(taxable);
            }
            add(new Line(d.code(), d.name(), kind, null, s.from(), s.to(), qty, rate, amount, r, taxable, exempt));
        }

        /**
         * Whether the gross-up probe counts the component as guaranteed net: the fixed Phase 1 scope (R2-19) unless a
         * scope is configured (BR-PAY-021), then exactly the listed components. Deductions never.
         */
        private boolean inNetScope(ComponentDef d, boolean variable) {
            CalcInput.NetScope scope = in.settings().netScope();
            if (d.type() == ComponentType.DEDUCTION) {
                return false;
            }
            if (scope == null) {
                return !variable && d.flags().grossNet().scope() != GrossNetScope.GROSS;
            }
            return scope.includes(d.code());
        }

        private BigDecimal evaluate(ComponentDef d) {
            SegmentContext ctx = new SegmentContext(in, s, d, elements, inputsIn(), this::prorate);
            try {
                Object v = d.formula().evaluate(ctx);
                if (v instanceof BigDecimal b) {
                    return b;
                }
                if (v instanceof Number n) {
                    return new BigDecimal(n.toString());
                }
                warn("formula-not-amount:" + d.code(), "ERROR", "The formula of " + d.code() + " is not an amount");
                return BigDecimal.ZERO;
            } catch (EvaluationException e) {
                warn("formula-error:" + d.code(), "ERROR", "The formula of " + d.code() + " failed: "
                        + e.getMessage());
                return BigDecimal.ZERO;
            } catch (CalcError e) {
                throw e;
            } catch (RuntimeException e) {
                warn("formula-error:" + d.code(), "ERROR", "The formula of " + d.code() + " failed: "
                        + e.getClass().getSimpleName());
                return BigDecimal.ZERO;
            }
        }

        /** The segment's part of a monthly amount by the component's proration settings. */
        BigDecimal prorate(ComponentDef d, BigDecimal monthlyAmount) {
            TreatmentFlags.Proration p = d.flags().proration();
            if (p.prorated()) {
                if (p.basis() == ProrationBasis.CALENDAR_DAYS) {
                    return monthlyAmount.multiply(BigDecimal.valueOf(s.calendarDays()))
                            .divide(BigDecimal.valueOf(periodCalendar), SCALE, RoundingMode.HALF_UP);
                }
                return monthlyAmount.multiply(s.workedDays()).divide(std, SCALE, RoundingMode.HALF_UP);
            }
            BigDecimal share = monthlyAmount.multiply(BigDecimal.valueOf(s.calendarDays()))
                    .divide(BigDecimal.valueOf(employedCalendar), SCALE, RoundingMode.HALF_UP);
            NonProratedRule rule = p.nonProratedRule() == null ? NonProratedRule.FULL : p.nonProratedRule();
            return switch (rule) {
                case FULL -> share;
                case NONE -> partial ? BigDecimal.ZERO : share;
                case THRESHOLD -> p.thresholdDays() != null && totalPaid.compareTo(p.thresholdDays()) < 0
                        ? BigDecimal.ZERO : share;
            };
        }

        private BigDecimal inputSum(String code) {
            return inputsIn().stream().filter(v -> v.componentCode().equals(code)).map(VariableInput::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        private List<VariableInput> inputsIn() {
            return in.inputs().stream().filter(v -> {
                LocalDate d = v.effectiveDate();
                if (d == null) {
                    return s.to().equals(lastDay());
                }
                return !d.isBefore(s.from()) && !d.isAfter(s.to())
                        || d.isAfter(lastDay()) && s.to().equals(lastDay())
                        || d.isBefore(firstDay()) && s.from().equals(firstDay());
            }).toList();
        }

        private void overtime(BigDecimal otBasisMonthly) {
            if (mode == Mode.NET_SCOPE) {
                return;
            }
            BigDecimal stdHours = in.period().stdHours();
            boolean any = s.attendance().keySet().stream()
                    .anyMatch(c -> c.startsWith("OT_HOURS.") || "NIGHT_HOURS".equals(c));
            if (!any) {
                return;
            }
            if (stdHours == null || stdHours.signum() <= 0) {
                throw new CalcError("std-hours-missing", "The period has no standard hours for overtime");
            }
            BigDecimal hourly = otBasisMonthly.divide(stdHours, SCALE, RoundingMode.HALF_UP);
            for (Map.Entry<String, BigDecimal> e : new java.util.TreeMap<>(s.attendance()).entrySet()) {
                String cat = e.getKey();
                BigDecimal hours = e.getValue();
                if (hours.signum() == 0) {
                    continue;
                }
                if (cat.startsWith("OT_HOURS.")) {
                    String ot = cat.substring("OT_HOURS.".length());
                    boolean night = ot.endsWith("-N");
                    String baseCat = night ? ot.substring(0, ot.length() - 2) : ot;
                    BigDecimal floor = legal.entry(PayrollLegalKeys.OT_MIN_MULTIPLIER_PCT, baseCat, s.from());
                    BigDecimal company = in.settings().otMultiplierPct().get(baseCat);
                    BigDecimal mult = company != null && company.compareTo(floor) > 0 ? company : floor;
                    if (company != null && company.compareTo(floor) < 0) {
                        warn("ot-multiplier-below-floor:" + baseCat, "WARNING", "The company multiplier of "
                                + baseCat + " is below the legal floor; the floor is paid");
                    }
                    BigDecimal pct = mult;
                    if (night) {
                        pct = pct.add(legal.decimal(PayrollLegalKeys.OT_NIGHT_PREMIUM_PCT, s.from()));
                    }
                    BigDecimal pay = hours.multiply(hourly).multiply(pct).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
                    if (night) {
                        // ND 145/2020 art. 57: every night OT hour adds the premium on the day pay of the same kind
                        // of day: the OT rate of a rest day / holiday, or of a working day after day OT; 100% on
                        // a working day without day OT before
                        BigDecimal afterDay = s.nightOtAfterDay().getOrDefault(cat, BigDecimal.ZERO).min(hours);
                        BigDecimal dayRated = "OT-WD".equals(baseCat) ? afterDay : hours;
                        BigDecimal normalRated = hours.subtract(dayRated);
                        BigDecimal dayPct = legal.decimal(PayrollLegalKeys.OT_NIGHT_OT_DAY_PREMIUM_PCT, s.from());
                        pay = pay.add(dayRated.multiply(hourly).multiply(mult).multiply(dayPct)
                                .divide(HUNDRED.multiply(HUNDRED), SCALE, RoundingMode.HALF_UP));
                        pay = pay.add(normalRated.multiply(hourly).multiply(dayPct)
                                .divide(HUNDRED, SCALE, RoundingMode.HALF_UP));
                    }
                    BigDecimal r = RoundingRule.DEFAULT.apply(pay);
                    BigDecimal normal = RoundingRule.DEFAULT.apply(hours.multiply(hourly));
                    BigDecimal taxable = normal.min(r);
                    add(new Line(KernelCodes.OT_PAY, "Tiền làm thêm giờ", "EARNING", ot, s.from(), s.to(), hours,
                            hourly.multiply(pct).divide(HUNDRED, SCALE, RoundingMode.HALF_UP), pay, r, taxable,
                            r.subtract(taxable)));
                    elements.merge(KernelCodes.OT_PAY, pay, BigDecimal::add);
                } else if ("NIGHT_HOURS".equals(cat)) {
                    BigDecimal pct = legal.decimal(PayrollLegalKeys.OT_NIGHT_PREMIUM_PCT, s.from());
                    BigDecimal pay = hours.multiply(hourly).multiply(pct).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
                    BigDecimal r = RoundingRule.DEFAULT.apply(pay);
                    add(new Line(KernelCodes.NIGHT_PAY, "Phụ cấp làm đêm", "EARNING", null, s.from(), s.to(), hours,
                            hourly.multiply(pct).divide(HUNDRED, SCALE, RoundingMode.HALF_UP), pay, r,
                            BigDecimal.ZERO, r));
                    elements.merge(KernelCodes.NIGHT_PAY, pay, BigDecimal::add);
                }
            }
        }

        private void earning(String code, String name, String kind, String detail, BigDecimal qty, BigDecimal rate,
                BigDecimal amount, RoundingRule rounding) {
            elements.merge(code, amount, BigDecimal::add);
            if (amount.signum() == 0 && (qty == null || qty.signum() == 0)) {
                return;
            }
            BigDecimal r = rounding.apply(amount);
            add(new Line(code, name, kind, detail, s.from(), s.to(), qty, rate, amount, r, r, BigDecimal.ZERO));
        }

        private void info(String code, String name, String detail, BigDecimal qty, BigDecimal rate,
                BigDecimal amount) {
            add(new Line(code, name, "INFORMATION", detail, s.from(), s.to(), qty, rate, amount,
                    RoundingRule.DEFAULT.apply(amount), null, null));
        }

        /** Components in DAG order of their formula ELEMENT references, then calc order, then code. */
        private List<String> order(Set<String> codes) {
            ComponentGraph g = new ComponentGraph();
            Map<String, Integer> calcOrder = new HashMap<>();
            for (String c : codes) {
                g.addNode(c);
                ComponentDef d = in.components().get(c);
                if (d != null) {
                    calcOrder.put(c, d.calcOrder());
                    if (d.formula() != null) {
                        for (Dependency dep : d.formula().dependencies()) {
                            if (PayrollFunctions.ELEMENT.equals(dep.kind()) && codes.contains(dep.code())) {
                                g.addEdge(c, dep.code());
                            }
                        }
                    }
                }
            }
            return g.order(codes, calcOrder);
        }
    }

    // =================================================================================================== period

    private LocalDate firstDay() {
        LocalDate h = in.employee().hireDate();
        return h != null && h.isAfter(in.period().start()) ? h : in.period().start();
    }

    private LocalDate lastDay() {
        LocalDate e = in.employee().endDate();
        return e != null && e.isBefore(in.period().end()) ? e : in.period().end();
    }

    /** PARTIAL_EXEMPT components: the exempt part up to the cap over the period, spread over their lines. */
    private void applyPartialExemptions() {
        Map<String, List<Integer>> byCode = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            ComponentDef d = in.components().get(l.code());
            if (d != null && l.taxable() != null && d.flags().pit().treatment() == PitTreatment.PARTIAL_EXEMPT) {
                byCode.computeIfAbsent(l.code(), c -> new ArrayList<>()).add(i);
            }
        }
        // the housing rule (cap key = a maximum taxable share of the other taxable income) runs last, on the other
        // components' taxable parts after their own exemptions (TT 111/2013 art. 2.2.đ.9; decision P20-06)
        Map<String, List<Integer>> housing = new LinkedHashMap<>();
        byCode.entrySet().removeIf(e -> {
            String key = in.components().get(e.getKey()).flags().pit().capParamKey();
            if (PitCapKeys.isTaxableShareKey(key)) {
                housing.put(e.getKey(), e.getValue());
                return true;
            }
            return false;
        });
        for (Map.Entry<String, List<Integer>> e : byCode.entrySet()) {
            ComponentDef d = in.components().get(e.getKey());
            TreatmentFlags.Pit pit = d.flags().pit();
            BigDecimal cap = pit.capAmount();
            if (cap == null && pit.capParamKey() != null) {
                cap = legal.decimal(pit.capParamKey(), in.period().start());
            }
            if (cap == null) {
                warn("pit-cap-missing:" + d.code(), "ERROR", "Component " + d.code() + " is partly exempt without a"
                        + " cap; it is taxed in full");
                continue;
            }
            if (pit.capPeriod() == PitCapPeriod.YEAR) {
                warn("pit-yearly-cap:" + d.code(), "WARNING", "The yearly cap of " + d.code() + " is applied to this"
                        + " period alone (year-to-date use is not tracked yet)");
            }
            BigDecimal total = e.getValue().stream().map(i -> lines.get(i).amount())
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (total.signum() <= 0) {
                continue;
            }
            BigDecimal exemptTotal = total.min(cap);
            BigDecimal left = exemptTotal;
            List<Integer> idx = e.getValue();
            for (int k = 0; k < idx.size(); k++) {
                Line l = lines.get(idx.get(k));
                BigDecimal ex = k == idx.size() - 1 ? left
                        : exemptTotal.multiply(l.amount()).divide(total, 0, RoundingMode.HALF_UP);
                left = left.subtract(ex);
                lines.set(idx.get(k), new Line(l.code(), l.name(), l.kind(), l.detail(), l.segmentFrom(),
                        l.segmentTo(), l.quantity(), l.rate(), l.amountUnrounded(), l.amount(),
                        l.amount().subtract(ex), ex));
            }
        }
        if (!housing.isEmpty()) {
            applyHousing(housing);
        }
    }

    /**
     * Housing paid by the employer (TT 111/2013 art. 2.2.đ.9, decision P20-06): taxable at most {@code pct}% (LPS
     * {@code PIT.HOUSING.TAXABLE_MAX_PCT}, example 15 [verify-legal]) of the other taxable income of the run, housing
     * excluded; the rest is exempt. The same split as the preview ({@link PitSplitter}). With several runs in a month
     * the share is taken on this run's income alone (warning).
     */
    private void applyHousing(Map<String, List<Integer>> housing) {
        Set<Integer> housingLines = new java.util.HashSet<>();
        housing.values().forEach(housingLines::addAll);
        BigDecimal other = BigDecimal.ZERO;
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            if (!housingLines.contains(i) && l.taxable() != null) {
                other = other.add(l.taxable());
            }
        }
        other = other.max(BigDecimal.ZERO);
        if (in.pit() != null && in.pit().prior() != null && in.pit().prior().runs() > 0) {
            warn("pit-housing-run-only", "WARNING", "The housing taxable share is taken on this run's income alone"
                    + " (earlier runs of the month are not combined)");
        }
        for (Map.Entry<String, List<Integer>> e : housing.entrySet()) {
            ComponentDef d = in.components().get(e.getKey());
            BigDecimal pct = legal.decimal(d.flags().pit().capParamKey(), in.period().start());
            List<Integer> idx = e.getValue();
            BigDecimal total = idx.stream().map(i -> lines.get(i).amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (total.signum() <= 0) {
                continue;
            }
            BigDecimal exemptTotal = PitSplitter.split(new PitExemption.TaxableShareOfOtherIncome(pct), total, null,
                    other).exempt();
            BigDecimal left = exemptTotal;
            for (int k = 0; k < idx.size(); k++) {
                Line l = lines.get(idx.get(k));
                BigDecimal ex = k == idx.size() - 1 ? left
                        : exemptTotal.multiply(l.amount()).divide(total, PitSplitter.SCALE, RoundingMode.HALF_UP);
                left = left.subtract(ex);
                lines.set(idx.get(k), new Line(l.code(), l.name(), l.kind(), l.detail(), l.segmentFrom(),
                        l.segmentTo(), l.quantity(), l.rate(), l.amountUnrounded(), l.amount(),
                        l.amount().subtract(ex), ex));
            }
        }
    }

    /**
     * BR-PAY-027 / US-PAY-049: the pay of a full month of normal hours of each salary version (probation pay included)
     * against the minimum wage of the workplace region; hourly salaries against the hourly minimum. A shortfall is an
     * exception, never corrected.
     */
    private void minimumWage(List<Slice> slices, BigDecimal std) {
        // each salary version against each minimum in force during it (a legal change inside the period starts a
        // segment, BR-PAY-024: the part after the change is checked against the new minimum)
        Set<List<Object>> seen = new LinkedHashSet<>();
        for (Slice s : slices) {
            SalaryTerms t = s.salary();
            if (t == null || "PIECE".equals(t.salaryKind())) {
                continue;
            }
            boolean hourly = "HOURLY".equals(t.salaryKind());
            Optional<BigDecimal> min = regionalMinimum(hourly ? PayrollLegalKeys.MIN_WAGE_HOURLY
                    : PayrollLegalKeys.MIN_WAGE_MONTHLY, s.from());
            if (!seen.add(java.util.Arrays.asList(t, min.orElse(null)))) {
                continue;
            }
            if (min.isEmpty()) {
                warn("min-wage-region-unknown", "WARNING", "The workplace region is unknown: the minimum wage is not"
                        + " checked");
                continue;
            }
            // P20-02: probation pay is checked as paid unless the legal pack says the minimum binds the job salary only
            BigDecimal pay = legal.flag(PayrollLegalKeys.MIN_WAGE_APPLIES_TO_PROBATION, s.from(), true)
                    ? probation(t, t.base()) : t.base();
            if ("DAILY".equals(t.salaryKind())) {
                pay = pay.multiply(std);
            }
            if (pay.compareTo(min.get()) < 0) {
                warn("below-minimum-wage:" + t.validFrom() + ":" + s.from(), "ERROR", "The "
                        + (hourly ? "hourly" : "monthly") + " salary from " + t.validFrom() + " is below the regional"
                        + " minimum wage of region " + in.employee().minWageRegion() + " in force from " + s.from());
            }
        }
    }

    /**
     * The compulsory insurance and trade-union contributions of the month (BRD 04 §4.3, US-PAY-056..063): one
     * {@link CalcResult.Contribution} per type with its status, lines for the amounts; returns {employee SI+HI+UI,
     * employer total}. Rules:
     * <ul>
     * <li>basis (BR-PAY-041/042): the declared SI salary of the version in force on the last employed day, else base +
     * contract allowances in the SI salary + monthly components flagged {@code is_si_basis}; never prorated; raised to
     * the regional minimum wage; capped per type (SI / HI / OA_OD x reference level, UI x regional minimum);</li>
     * <li>status (BR-PAY-043/044): NOT_PARTICIPATING without a participation of the type; EXEMPT (counted, nothing due)
     * when the maternity days reach the threshold; NO_CONTRIBUTION when the days without work and pay reach it;</li>
     * <li>TNLĐ-BNN (BR-PAY-045): the legal entity's decided rate when the pack allows it, else the standard rate;</li>
     * <li>trade union (BR-PAY-046): KPCĐ on the SI basis when it applies to the legal entity, dues of members capped
     * at a share of the reference level (a deduction from net, not from taxable income); none in a month without
     * SI.</li>
     * </ul>
     */
    private BigDecimal[] insurance(List<Slice> slices, Slice lastSlice, LocalDate first, LocalDate last) {
        BigDecimal ee = BigDecimal.ZERO;
        BigDecimal er = BigDecimal.ZERO;
        CalcInput.Employee emp = in.employee();
        SalaryTerms terms = lastSlice.salary();
        if (terms == null) {
            return new BigDecimal[] {ee, er};
        }
        LocalDate asOf = last;
        BigDecimal nonWork;
        BigDecimal maternity = slices.stream().map(s -> Segmenter.sumPrefix(s.attendance(), "SI_LEAVE_DAYS.MATERNITY"))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        // QĐ 595 / BR-PAY-043 (decision P20-01): the working days of the period before the hire or after the leaving
        // date are days without work and without pay, with or without a timesheet (a joiner / leaver of the month)
        long employed = slices.stream().mapToLong(sl -> Segmenter.workingDays(in.period(), sl.from(), sl.to())).sum();
        BigDecimal outside = BigDecimal.valueOf(
                Segmenter.workingDays(in.period(), in.period().start(), in.period().end()) - employed);
        if (in.attendance().isEmpty()) {
            nonWork = outside.add(BigDecimal.valueOf(suspendedDays));
        } else if (in.attendance().stream().anyMatch(a -> "SI_NONWORK_DAYS".equals(a.category()))) {
            // T&A's SI_NONWORK_DAYS cover the employed days only
            nonWork = slices.stream().map(s -> Segmenter.sum(s.attendance(), "SI_NONWORK_DAYS"))
                    .reduce(outside, BigDecimal::add);
        } else {
            nonWork = slices.stream().map(s -> s.unpaidDays().add(s.siLeaveDays()))
                    .reduce(outside, BigDecimal::add).add(BigDecimal.valueOf(suspendedDays));
        }
        BigDecimal threshold = legal.decimal(PayrollLegalKeys.INSURANCE_EXEMPT_NONWORK_DAYS, asOf);
        String status = "CONTRIBUTE";
        String reason = null;
        if (maternity.signum() > 0 && maternity.compareTo(threshold) >= 0) {
            status = "EXEMPT";
            reason = "MATERNITY";
        } else if (nonWork.compareTo(threshold) >= 0) {
            status = "NO_CONTRIBUTION";
            reason = "NONWORK_DAYS";
            warn("insurance-exempt-nonwork-days", "WARNING", "No SI / HI / UI this month: the days without work and"
                    + " pay reach the threshold");
        }

        // declared basis
        BigDecimal declared = terms.siSalary();
        if (declared == null) {
            declared = monthly(terms);
            for (ContractAllowance a : terms.allowances()) {
                if (a.amount() != null && (a.inSiSalary() || flags(a.componentCode()).bases().si())) {
                    declared = declared.add(a.amount());
                }
            }
            for (ComponentDef d : in.components().values()) {
                if (d.inStructure() && d.formula() == null && d.defaultAmount() != null && d.flags().bases().si()
                        && (d.method() == CalcMethod.FIXED || d.method() == CalcMethod.ATTENDANCE)
                        && terms.allowances().stream().noneMatch(a -> a.componentCode().equals(d.code()))) {
                    declared = declared.add(d.defaultAmount());
                }
            }
        }
        Optional<BigDecimal> regional = regionalMinimum(PayrollLegalKeys.MIN_WAGE_MONTHLY, asOf);
        if (regional.isPresent() && declared.compareTo(regional.get()) < 0 && !emp.insured().isEmpty()
                && "CONTRIBUTE".equals(status)) {
            warn("si-basis-raised-to-minimum", "WARNING", "The SI salary is below the regional minimum wage; the"
                    + " minimum is declared");
            declared = regional.get();
        }

        Map<String, BigDecimal> eeRate = legal.decimals(PayrollLegalKeys.INSURANCE_EE_RATE, asOf);
        Map<String, BigDecimal> erRate = legal.decimals(PayrollLegalKeys.INSURANCE_ER_RATE, asOf);
        Map<String, BigDecimal> capMult = legal.decimals(PayrollLegalKeys.INSURANCE_CAP_MULTIPLIER, asOf);
        BigDecimal reference = legal.decimal(PayrollLegalKeys.INSURANCE_REFERENCE_LEVEL, asOf);
        BigDecimal siBasis = null;
        for (String type : List.of("SI", "HI", "UI", "OA_OD")) {
            if (!emp.insured().contains(type)) {
                contributions.add(new CalcResult.Contribution(type, "NOT_PARTICIPATING", null, BigDecimal.ZERO,
                        null, null, null, BigDecimal.ZERO, BigDecimal.ZERO));
                continue;
            }
            BigDecimal capBase = reference;
            String capKey = "OA_OD".equals(type) ? "SI" : type;
            if ("UI".equals(type)) {
                if (regional.isPresent()) {
                    capBase = regional.get();
                } else {
                    warn("min-wage-region-unknown", "WARNING", "The workplace region is unknown; the UI cap uses the"
                            + " reference level");
                }
            }
            BigDecimal mult = capMult.get(capKey);
            if (mult == null) {
                throw CalcError.legal(PayrollLegalKeys.INSURANCE_CAP_MULTIPLIER, "has no value for " + capKey);
            }
            BigDecimal cap = capBase.multiply(mult);
            BigDecimal basis = declared.min(cap);
            if ("SI".equals(type)) {
                siBasis = basis;
            }
            boolean employerOnly = "OA_OD".equals(type);
            BigDecimal eePct = employerOnly ? null : eeRate.get(type);
            if (!employerOnly && eePct == null) {
                throw CalcError.legal(PayrollLegalKeys.INSURANCE_EE_RATE, "has no value for " + type);
            }
            BigDecimal erPct = employerOnly ? oaOdRate(erRate.get("OA_OD"), asOf) : erRate.get(type);
            if (erPct == null) {
                throw CalcError.legal(PayrollLegalKeys.INSURANCE_ER_RATE, "has no value for " + type);
            }
            BigDecimal eeAmt = BigDecimal.ZERO;
            BigDecimal erAmt = BigDecimal.ZERO;
            if ("CONTRIBUTE".equals(status)) {
                if (eePct != null) {
                    eeAmt = basis.multiply(eePct).divide(HUNDRED, 0, RoundingMode.HALF_UP);
                    add(new Line(type + "_EE", SystemComponentNames.of(type + "_EE").vi(), "EMPLOYEE_CONTRIBUTION", type, first, last,
                            basis, eePct, eeAmt, eeAmt, null, null));
                    ee = ee.add(eeAmt);
                }
                erAmt = basis.multiply(erPct).divide(HUNDRED, 0, RoundingMode.HALF_UP);
                add(new Line(type + "_ER", SystemComponentNames.of(type + "_ER").vi(), "EMPLOYER_CONTRIBUTION", type, first,
                        last, basis, erPct, erAmt, erAmt, null, null));
                er = er.add(erAmt);
            }
            contributions.add(new CalcResult.Contribution(type, status, reason, basis, cap, eePct, erPct, eeAmt,
                    erAmt));
        }

        // trade union: KPCĐ (employer) and dues (members)
        boolean member = emp.tradeUnionMember();
        if (emp.kpcd() || member) {
            BigDecimal siCap = capMult.get("SI") == null ? declared : reference.multiply(capMult.get("SI"));
            BigDecimal basis = siBasis != null ? siBasis : declared.min(siCap);
            BigDecimal dues = BigDecimal.ZERO;
            BigDecimal kpcd = BigDecimal.ZERO;
            BigDecimal duesPct = null;
            BigDecimal kpcdPct = null;
            String tuStatus = !"CONTRIBUTE".equals(status) ? status
                    : emp.insured().contains("SI") ? "CONTRIBUTE" : "NOT_PARTICIPATING";
            if ("CONTRIBUTE".equals(tuStatus)) {
                if (emp.kpcd()) {
                    kpcdPct = legal.decimal(PayrollLegalKeys.TRADE_UNION_ER_RATE, asOf);
                    kpcd = basis.multiply(kpcdPct).divide(HUNDRED, 0, RoundingMode.HALF_UP);
                    add(new Line(KernelCodes.TU_ER, "Kinh phí công đoàn", "EMPLOYER_CONTRIBUTION", "TU", first, last,
                            basis, kpcdPct, kpcd, kpcd, null, null));
                    er = er.add(kpcd);
                }
                if (member && mode == Mode.FULL) {
                    duesPct = legal.decimal(PayrollLegalKeys.TRADE_UNION_EE_RATE, asOf);
                    BigDecimal capDues = reference.multiply(legal.decimal(
                            PayrollLegalKeys.TRADE_UNION_EE_CAP_REFERENCE_PCT, asOf)).divide(HUNDRED, 0,
                            RoundingMode.HALF_UP);
                    dues = basis.multiply(duesPct).divide(HUNDRED, 0, RoundingMode.HALF_UP).min(capDues);
                    add(new Line(KernelCodes.TU_EE, "Đoàn phí công đoàn", "DEDUCTION", "TU", first, last, basis,
                            duesPct, dues, dues, null, null));
                }
            }
            contributions.add(new CalcResult.Contribution("TU", tuStatus, "CONTRIBUTE".equals(tuStatus) ? null
                    : reason, basis, null, duesPct, kpcdPct, dues, kpcd));
        }
        return new BigDecimal[] {ee, er};
    }

    /** BR-PAY-045: the legal entity's decided TNLĐ-BNN rate when the pack allows it, else the standard. */
    private BigDecimal oaOdRate(BigDecimal standard, LocalDate asOf) {
        BigDecimal decided = in.employee().oaOdRatePct();
        if (decided == null) {
            return standard;
        }
        Object allowed = legal.raw(PayrollLegalKeys.INSURANCE_OA_OD_ALLOWED_PCT, asOf).orElse(null);
        if (allowed instanceof List<?> list && list.stream().anyMatch(x -> x != null
                && new BigDecimal(x.toString()).compareTo(decided) == 0)) {
            return decided;
        }
        warn("oa-od-rate-not-allowed", "WARNING", "The legal entity's TNLĐ-BNN rate is not one the legal pack allows;"
                + " the standard rate is applied");
        return standard;
    }

    /**
     * PIT of the run (US-PAY-068..073). The method: the profile override, else FLAT_20 for non-residents (BR-PAY-053),
     * else for an employment without a labour contract of at least 3 months the casual rate per payment from the
     * threshold unless a valid 08/CK-TNCN is on file (BR-PAY-054/055), else PROGRESSIVE. Progressive and non-resident
     * tax are month-cumulative (BR-PAY-052): the base adds the earlier runs of the tax month, the family deduction
     * counts once, and the run withholds the month's tax less what was already withheld. The family deduction applies
     * only on the PIT-primary employment of a resident (R2-16); PIT-deductible deductions are DEDUCTION components
     * marked EXEMPT (in full, e.g. charity) or PARTIAL_EXEMPT (up to their monthly cap, e.g. voluntary pension).
     */
    private CalcResult.Pit pit(BigDecimal taxable, BigDecimal exemptIncome, BigDecimal eeIns, LocalDate first,
            LocalDate last) {
        CalcInput.Employee emp = in.employee();
        CalcInput.Pit ctx = in.pit();
        CalcInput.Prior prior = ctx.prior();
        LocalDate asOf = last;
        LocalDate taxMonth = ctx.taxMonth() != null ? ctx.taxMonth().withDayOfMonth(1) : in.period().end()
                .withDayOfMonth(1);
        String residency = "NON_RESIDENT".equals(emp.taxResidency()) ? "NON_RESIDENT" : "RESIDENT";
        String method = emp.pitMethod();
        String basis = method == null ? null : "OVERRIDE";
        if (method == null) {
            if ("NON_RESIDENT".equals(residency)) {
                method = "FLAT_20";
            } else if (ctx.shortContract()) {
                if (ctx.commitment()) {
                    method = "NONE";
                    basis = "COMMITMENT";
                } else if (taxable.compareTo(legal.decimal(PayrollLegalKeys.PIT_CASUAL_THRESHOLD, asOf)) < 0) {
                    method = "NONE";
                    basis = "BELOW_THRESHOLD";
                } else {
                    method = "FLAT_10";
                }
            } else {
                method = "PROGRESSIVE";
            }
        }
        if (mode == Mode.FULL) {
            primaryChecks(residency, method);
        }
        BigDecimal self = BigDecimal.ZERO;
        BigDecimal dependantDeduction = BigDecimal.ZERO;
        int dependants = 0;
        boolean familyApplied = false;
        BigDecimal other = pitDeductible(prior, asOf);
        BigDecimal assessable;
        BigDecimal monthTotal;
        BigDecimal already = BigDecimal.ZERO;
        BigDecimal tax;
        switch (method) {
            case "PROGRESSIVE" -> {
                if (emp.familyDeduction() && "RESIDENT".equals(residency)) {
                    familyApplied = true;
                    dependants = emp.dependants();
                    self = legal.decimal(PayrollLegalKeys.PIT_DEDUCTION_SELF, asOf);
                    dependantDeduction = dependants == 0 ? BigDecimal.ZERO
                            : legal.decimal(PayrollLegalKeys.PIT_DEDUCTION_DEPENDANT, asOf)
                                    .multiply(BigDecimal.valueOf(dependants));
                }
                assessable = prior.taxable().add(taxable).subtract(prior.insurance()).subtract(eeIns)
                        .subtract(prior.otherDeductions()).subtract(other).subtract(self)
                        .subtract(dependantDeduction).max(BigDecimal.ZERO);
                monthTotal = progressive(assessable, legal.brackets(PayrollLegalKeys.PIT_BRACKETS, asOf));
                already = prior.withheld();
                tax = monthTotal.subtract(already);
            }
            case "FLAT_20" -> {
                assessable = prior.taxable().add(taxable);
                monthTotal = flat(assessable, PayrollLegalKeys.PIT_NON_RESIDENT_RATE, asOf);
                already = prior.withheld();
                tax = monthTotal.subtract(already);
            }
            case "FLAT_10" -> {
                // per payment (BR-PAY-054), no month accumulation
                assessable = taxable;
                monthTotal = flat(taxable, PayrollLegalKeys.PIT_CASUAL_RATE, asOf).add(prior.withheld());
                already = prior.withheld();
                tax = monthTotal.subtract(already);
            }
            case "NONE" -> {
                assessable = BigDecimal.ZERO;
                monthTotal = prior.withheld();
                already = prior.withheld();
                tax = BigDecimal.ZERO;
            }
            default -> throw new CalcError("invalid-pit-method", "Unknown PIT method " + method);
        }
        if (tax.signum() < 0 && mode == Mode.FULL) {
            warn("pit-over-withheld", "WARNING", "Earlier runs of the tax month withheld more PIT than the month"
                    + " is due; this run refunds the difference");
        }
        if (mode == Mode.FULL || tax.signum() != 0) {
            add(new Line(KernelCodes.PIT, "Thuế TNCN", "TAX", method, first, last, assessable, null, tax, tax, null,
                    null));
        }
        BigDecimal borne = employerBornePit == null ? BigDecimal.ZERO : employerBornePit;
        return new CalcResult.Pit(taxMonth, residency, method, basis, familyApplied, taxable, exemptIncome, eeIns,
                self, dependants, dependantDeduction, other, assessable, monthTotal, already, tax, borne);
    }

    /** US-PAY-072: one PIT-primary employment per person in the month when the person has several. */
    private void primaryChecks(String residency, String method) {
        CalcInput.Pit ctx = in.pit();
        if (ctx.employments() > 1 && ctx.familyClaims() == 0 && "RESIDENT".equals(residency)) {
            warn("pit-primary-missing", "WARNING", "The person has " + ctx.employments() + " employments and none"
                    + " claims the PIT family deduction this month; no family deduction is applied");
        }
        if (ctx.familyClaims() > 1 && in.employee().familyDeduction() && "PROGRESSIVE".equals(method)) {
            warn("pit-primary-duplicate", "ERROR", ctx.familyClaims() + " employments of the person claim the PIT"
                    + " family deduction this month; only one PIT-primary employment is allowed");
        }
    }

    /**
     * The PIT-deductible deductions of this run: DEDUCTION lines whose component is EXEMPT (in full) or PARTIAL_EXEMPT
     * (up to its monthly cap, counting what earlier runs of the month already deducted).
     */
    private BigDecimal pitDeductible(CalcInput.Prior prior, LocalDate asOf) {
        Map<String, BigDecimal> byCode = new LinkedHashMap<>();
        for (Line l : lines) {
            ComponentDef d = in.components().get(l.code());
            if (d == null || !"DEDUCTION".equals(l.kind())) {
                continue;
            }
            PitTreatment t = d.flags().pit().treatment();
            if (t == PitTreatment.EXEMPT || t == PitTreatment.PARTIAL_EXEMPT) {
                byCode.merge(l.code(), l.amount(), BigDecimal::add);
            }
        }
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal priorLeft = prior.otherDeductions();
        for (Map.Entry<String, BigDecimal> e : byCode.entrySet()) {
            ComponentDef d = in.components().get(e.getKey());
            BigDecimal amount = e.getValue().max(BigDecimal.ZERO);
            TreatmentFlags.Pit pit = d.flags().pit();
            if (pit.treatment() == PitTreatment.PARTIAL_EXEMPT) {
                BigDecimal cap = pit.capAmount();
                if (cap == null && pit.capParamKey() != null) {
                    cap = legal.decimal(pit.capParamKey(), asOf);
                }
                if (cap == null) {
                    warn("pit-cap-missing:" + d.code(), "ERROR", "Deduction " + d.code() + " is partly PIT-deductible"
                            + " without a cap; it is not deducted from taxable income");
                    continue;
                }
                if (pit.capPeriod() == PitCapPeriod.YEAR) {
                    warn("pit-yearly-cap:" + d.code(), "WARNING", "The yearly cap of " + d.code() + " is applied to"
                            + " this period alone (year-to-date use is not tracked yet)");
                }
                // earlier runs of the month used the cap first (prior deductions are not split by component)
                BigDecimal usedBefore = priorLeft.min(cap);
                priorLeft = priorLeft.subtract(usedBefore);
                amount = amount.min(cap.subtract(usedBefore).max(BigDecimal.ZERO));
            }
            total = total.add(amount);
        }
        return total;
    }

    private BigDecimal flat(BigDecimal base, String rateKey, LocalDate asOf) {
        return base.multiply(legal.decimal(rateKey, asOf)).divide(HUNDRED, 0, RoundingMode.HALF_UP);
    }

    static BigDecimal progressive(BigDecimal assessable, List<Bracket> brackets) {
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal floor = BigDecimal.ZERO;
        for (Bracket b : brackets) {
            if (assessable.compareTo(floor) <= 0) {
                break;
            }
            BigDecimal top = b.upTo() == null ? assessable : assessable.min(b.upTo());
            tax = tax.add(top.subtract(floor).multiply(b.ratePct()));
            if (b.upTo() == null) {
                break;
            }
            floor = b.upTo();
        }
        return tax.divide(HUNDRED, 0, RoundingMode.HALF_UP);
    }

    /** The minimum wage of the workplace region from a by-region map parameter. */
    Optional<BigDecimal> regionalMinimum(String key, LocalDate asOf) {
        String region = in.employee().minWageRegion();
        if (region == null) {
            return Optional.empty();
        }
        BigDecimal v = legal.decimals(key, asOf).get(region);
        return Optional.ofNullable(v);
    }

    // =================================================================================================== helpers

    /**
     * The monthly amount of a salary version: a DAILY salary is a rate per standard day and an HOURLY salary a rate per
     * standard hour (the minimum-wage check reads them the same way); MONTHLY and PIECE bases are monthly amounts.
     */
    private BigDecimal monthly(SalaryTerms t) {
        if (t.base() == null) {
            return null;
        }
        return switch (t.salaryKind() == null ? "MONTHLY" : t.salaryKind()) {
            case "DAILY" -> t.base().multiply(in.period().stdDays());
            case "HOURLY" -> {
                BigDecimal hours = in.period().stdHours();
                if (hours == null || hours.signum() <= 0) {
                    throw new CalcError("std-hours-missing", "The period has no standard hours for an hourly salary");
                }
                yield t.base().multiply(hours);
            }
            default -> t.base();
        };
    }

    private static BigDecimal probation(SalaryTerms t, BigDecimal amount) {
        if (amount == null) {
            return BigDecimal.ZERO;
        }
        return t.probationPct() == null ? amount
                : amount.multiply(t.probationPct()).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
    }

    private TreatmentFlags flags(String code) {
        ComponentDef d = in.components().get(code);
        return d == null ? TreatmentFlags.DEFAULT : d.flags();
    }

    private static BigDecimal rounded(BigDecimal amount) {
        return RoundingRule.DEFAULT.apply(amount);
    }

    private BigDecimal sum(List<String> kinds) {
        return lines.stream().filter(l -> kinds.contains(l.kind())).map(Line::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Working days of the period under a contract suspension (US-PAY-053): days without work for SI. */
    private long suspendedDays;

    /**
     * US-PAY-053 (decision P14-06): per working day of the employment, a suspension takes away the day's share of the
     * monthly salary (no timesheet) and a temporary transfer tops it up to the protected wage. The day's share is
     * {@code monthly / working days of the period}, as the standard days are spread when there is no timesheet.
     */
    private void interruptions(List<Slice> slices) {
        CalcInput.Period p = in.period();
        long periodWorking = Segmenter.workingDays(p, p.start(), p.end());
        if (periodWorking <= 0) {
            return;
        }
        BigDecimal perDay = BigDecimal.valueOf(periodWorking);
        BigDecimal unpaid = BigDecimal.ZERO;
        BigDecimal topUp = BigDecimal.ZERO;
        long protectedDays = 0;
        LocalDate suspFrom = null;
        LocalDate suspTo = null;
        LocalDate protFrom = null;
        LocalDate protTo = null;
        boolean timesheet = !in.attendance().isEmpty();
        for (Slice s : slices) {
            SalaryTerms t = s.salary();
            if (t == null || !"MONTHLY".equals(t.salaryKind())) {
                continue;
            }
            BigDecimal base = probation(t, t.base());
            for (LocalDate d = s.from(); !d.isAfter(s.to()); d = d.plusDays(1)) {
                if (p.workingDay() != null && !p.workingDay().test(d)) {
                    continue;
                }
                final LocalDate day = d;
                boolean suspended = in.interruptions().stream()
                        .anyMatch(i -> "SUSPENSION".equals(i.kind()) && i.covers(day));
                if (suspended) {
                    suspendedDays++;
                    if (!timesheet) {
                        unpaid = unpaid.add(base.divide(perDay, SCALE, RoundingMode.HALF_UP));
                    }
                    suspFrom = suspFrom == null ? d : suspFrom;
                    suspTo = d;
                    continue;
                }
                for (CalcInput.Interruption i : in.interruptions()) {
                    if (!"TEMP_TRANSFER".equals(i.kind()) || !i.covers(d) || i.previousWage() == null) {
                        continue;
                    }
                    BigDecimal floor;
                    if (i.protectedUntil() != null && !d.isAfter(i.protectedUntil())) {
                        floor = i.previousWage();
                    } else {
                        floor = i.floorPct() == null ? BigDecimal.ZERO
                                : i.previousWage().multiply(i.floorPct()).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
                        if (i.notBelowMinimum()) {
                            Optional<BigDecimal> min = regionalMinimum(PayrollLegalKeys.MIN_WAGE_MONTHLY, d);
                            if (min.isPresent()) {
                                floor = floor.max(min.get());
                            }
                        }
                    }
                    BigDecimal gap = floor.subtract(base);
                    if (gap.signum() > 0) {
                        topUp = topUp.add(gap.divide(perDay, SCALE, RoundingMode.HALF_UP));
                        protectedDays++;
                        protFrom = protFrom == null ? d : protFrom;
                        protTo = d;
                    }
                    break;
                }
            }
        }
        if (unpaid.signum() > 0) {
            BigDecimal amount = rounded(unpaid).negate();
            add(new Line(KernelCodes.SUSPENSION_UNPAID, "Tạm hoãn hợp đồng lao động", "EARNING", "SUSPENSION",
                    suspFrom, suspTo, BigDecimal.valueOf(suspendedDays), null, unpaid.negate(), amount, amount,
                    null));
        }
        if (topUp.signum() > 0) {
            BigDecimal amount = rounded(topUp);
            add(new Line(KernelCodes.WAGE_PROTECTION, "Bảo đảm tiền lương khi chuyển làm công việc khác", "EARNING",
                    "TEMP_TRANSFER", protFrom, protTo, BigDecimal.valueOf(protectedDays), null, topUp, amount, amount,
                    null));
        }
    }

    /** The line of an adjustment, dated by its own period (the origin period of a retro delta). */
    private static Line adjustment(CalcInput.Adjustment a, List<Slice> slices) {
        LocalDate from = a.from() != null ? a.from() : slices.getFirst().from();
        LocalDate to = a.to() != null ? a.to() : slices.getLast().to();
        BigDecimal taxable = null;
        BigDecimal exempt = a.exempt();
        if ("EARNING".equals(a.kind()) || "ALLOWANCE".equals(a.kind())) {
            taxable = a.taxable() != null ? a.taxable() : a.amount();
            exempt = exempt != null ? exempt : a.amount().subtract(taxable);
        }
        return new Line(a.code(), a.name(), a.kind(), a.detail(), from, to, null, null, a.amount(), a.amount(),
                taxable, exempt);
    }

    private void add(Line l) {
        lines.add(l);
    }

    private void warn(String key, String severity, String message) {
        if (warned.add(key)) {
            String code = key.contains(":") ? key.substring(0, key.indexOf(':')) : key;
            exceptions.add(new CalcResult.Exception(code, severity, message));
        }
    }
}

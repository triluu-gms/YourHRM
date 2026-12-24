package vn.yourhrm.payroll.internal.domain.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernel;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.GrossNetScope;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.formula.EmployeeAttribute;

/**
 * Run domain (US-PAY-028..033, 041): the sealed input snapshot replays to the same result hash, chunks keep a
 * person's employments together, the exception levels and the change report. Legal values are BRD §5 examples
 * ({@code [verify-legal]}).
 */
class RunDomainTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final LocalDate JAN31 = LocalDate.of(2027, 1, 31);

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static Map<String, Object> law() {
        Map<String, Object> m = new HashMap<>();
        m.put(PayrollLegalKeys.INSURANCE_EE_RATE, Map.of("SI", d("8"), "HI", d("1.5"), "UI", d("1")));
        m.put(PayrollLegalKeys.INSURANCE_ER_RATE, Map.of("SI", d("17"), "HI", d("3"), "UI", d("1"),
                "OA_OD", d("0.5")));
        m.put(PayrollLegalKeys.INSURANCE_REFERENCE_LEVEL, 2340000);           // an integer, as JSON may give it
        m.put(PayrollLegalKeys.INSURANCE_CAP_MULTIPLIER, Map.of("SI", d("20"), "HI", d("20"), "UI", d("20")));
        m.put(PayrollLegalKeys.INSURANCE_EXEMPT_NONWORK_DAYS, d("14"));
        Map<String, Object> b1 = new LinkedHashMap<>();
        b1.put("upTo", d("5000000"));
        b1.put("rate", d("5"));
        Map<String, Object> b2 = new LinkedHashMap<>();
        b2.put("upTo", null);
        b2.put("rate", d("10"));
        m.put(PayrollLegalKeys.PIT_BRACKETS, List.of(b1, b2));
        m.put(PayrollLegalKeys.PIT_DEDUCTION_SELF, d("11000000"));
        m.put(PayrollLegalKeys.PIT_DEDUCTION_DEPENDANT, d("4400000"));
        m.put(PayrollLegalKeys.PIT_NON_RESIDENT_RATE, d("20"));
        m.put(PayrollLegalKeys.MIN_WAGE_MONTHLY, Map.of("I", d("4960000")));
        m.put(PayrollLegalKeys.MIN_WAGE_HOURLY, Map.of("I", d("23800")));
        m.put("PIT.EXEMPT.MEAL_MONTHLY", d("730000"));
        return m;
    }

    static CalcInput input() {
        Map<String, Object> law = law();
        CalcInput.Period p = new CalcInput.Period(JAN1, JAN31, d("21"), d("168"),
                day -> day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY,
                List.of());
        Map<EmployeeAttribute, Object> attrs = new HashMap<>();
        attrs.put(EmployeeAttribute.HIRE_DATE, LocalDate.of(2020, 1, 1));
        attrs.put(EmployeeAttribute.PAY_BASIS, "GROSS");
        attrs.put(EmployeeAttribute.AGREED_SALARY, d("20000000.0000"));
        attrs.put(EmployeeAttribute.IS_TRADE_UNION_MEMBER, false);
        CalcInput.Employee e = new CalcInput.Employee(LocalDate.of(2020, 1, 1), null, "RESIDENT", null, 1, true,
                Set.of("SI", "HI", "UI", "OA_OD"), "I", attrs, false, false, null);
        TreatmentFlags meal = new TreatmentFlags(new TreatmentFlags.Pit(PitTreatment.PARTIAL_EXEMPT,
                "PIT.EXEMPT.MEAL_MONTHLY", null, null), new TreatmentFlags.Bases(false, false, false, false, false,
                false), new TreatmentFlags.Proration(false, null, null, null),
                new TreatmentFlags.GrossNet(GrossNetScope.BOTH, false));
        ComponentDef lunch = new ComponentDef("ALW_MEAL", "Ăn trưa", ComponentType.ALLOWANCE, CalcMethod.FIXED,
                d("1000000"), null, meal, RoundingRule.DEFAULT, 5, true, true);
        ComponentDef bonus = new ComponentDef("BONUS", "Thưởng", ComponentType.EARNING, CalcMethod.MANUAL, null,
                null, TreatmentFlags.DEFAULT, RoundingRule.DEFAULT, 20, false, false);
        return new CalcInput(p, e, List.of(new SalaryTerms(JAN1.minusYears(1), null, "GROSS", "MONTHLY",
                d("20000000.0000"), null, null, null, List.of())), List.of(),
                List.of(new CalcInput.VariableInput("BONUS", d("3000000"), null)),
                Map.of("ALW_MEAL", lunch, "BONUS", bonus), (key, asOf) -> Optional.ofNullable(law.get(key)), null,
                null, new CalcInput.Pit(JAN1, new CalcInput.Prior(d("1000000"), BigDecimal.ZERO, BigDecimal.ZERO,
                        d("50000"), 1), false, false, 1, 1));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> roundTrip(Map<String, Object> payload) {
        String json = RunSnapshot.seal(payload).json();
        return JsonMapper.builder().build().readValue(json, Map.class);
    }

    @Test
    void theSealedSnapshotReplaysToTheSameResult() {
        CalcInput original = input();
        RunSnapshot.Recorder rec = new RunSnapshot.Recorder(original);
        CalcResult first = PayrollKernel.calculate(rec.input());
        Map<String, Object> payload = RunSnapshot.encode(rec, Map.of(), Map.of("employmentId", UUID.randomUUID()));
        RunSnapshot.Sealed sealed = RunSnapshot.seal(payload);
        assertThat(sealed.sha256()).matches("[0-9a-f]{64}");

        CalcInput decoded = RunSnapshot.decode(roundTrip(payload), ref -> {
            throw new AssertionError("no formula");
        });
        CalcResult replay = PayrollKernel.calculate(decoded);
        assertThat(RunResults.sha256(replay)).isEqualTo(RunResults.sha256(first));
        assertThat(replay.totals().net()).isEqualByComparingTo(first.totals().net());
        assertThat(replay.pit().alreadyWithheld()).isEqualByComparingTo("50000");
        assertThat(decoded.employee().attributes().get(EmployeeAttribute.HIRE_DATE))
                .isEqualTo(LocalDate.of(2020, 1, 1));
        // the payload of the decoded input seals to the same hash: canonical and stable
        RunSnapshot.Recorder again = new RunSnapshot.Recorder(decoded);
        PayrollKernel.calculate(again.input());
        assertThat(RunSnapshot.seal(RunSnapshot.encode(again, Map.of(), Map.of("employmentId",
                ((Map<String, Object>) payload.get("header")).get("employmentId")))).sha256())
                .isEqualTo(sealed.sha256());
    }

    @Test
    void aReadOutsideTheRecordIsAnError() {
        RunSnapshot.Recorder rec = new RunSnapshot.Recorder(input());
        PayrollKernel.calculate(rec.input());
        Map<String, Object> payload = roundTrip(RunSnapshot.encode(rec, Map.of(), null));
        CalcInput decoded = RunSnapshot.decode(payload, ref -> null);
        assertThatThrownBy(() -> decoded.legal().value("SOMETHING.ELSE", JAN1)).isInstanceOf(CalcError.class)
                .hasMessageContaining("snapshot");
        assertThatThrownBy(() -> decoded.period().workingDay().test(LocalDate.of(2030, 1, 1)))
                .isInstanceOf(CalcError.class);
    }

    @Test
    void chunksKeepAPersonTogether() {
        UUID p1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID p2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID p3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
        List<RunChunks.Member> pop = List.of(new RunChunks.Member(UUID.randomUUID(), p2),
                new RunChunks.Member(UUID.randomUUID(), p1), new RunChunks.Member(UUID.randomUUID(), p1),
                new RunChunks.Member(UUID.randomUUID(), p3));
        List<List<RunChunks.Member>> chunks = RunChunks.split(pop, 1);
        assertThat(chunks).hasSize(3);
        assertThat(chunks.getFirst()).hasSize(2).allMatch(m -> m.personId().equals(p1));
        assertThat(RunChunks.split(pop, 250)).hasSize(1);
        assertThat(RunChunks.split(List.of(), 250)).isEmpty();
    }

    @Test
    void exceptionLevelsAreConfigurable() {
        CalcResult r = PayrollKernel.calculate(input());
        RunChecks.EmployeeFacts facts = new RunChecks.EmployeeFacts(false, "invalid-check-digit", false, true,
                false, true, d("10000000"), true);
        List<RunChecks.Finding> f = RunChecks.employee(r, facts, RunChecks.Thresholds.DEFAULT, Map.of());
        assertThat(f).extracting(RunChecks.Finding::code).contains(RunChecks.BANK_MISSING,
                RunChecks.TAX_CODE_INVALID, RunChecks.SI_NUMBER_MISSING, RunChecks.VARIANCE_ABOVE_THRESHOLD);
        assertThat(RunChecks.status(false, f)).isEqualTo("WARNING");
        List<RunChecks.Finding> strict = RunChecks.employee(r, facts, RunChecks.Thresholds.DEFAULT,
                Map.of(RunChecks.BANK_MISSING, "BLOCK", RunChecks.SI_NUMBER_MISSING, "OFF"));
        assertThat(strict).extracting(RunChecks.Finding::code).doesNotContain(RunChecks.SI_NUMBER_MISSING);
        assertThat(RunChecks.status(false, strict)).isEqualTo("EXCEPTION");
        assertThat(RunChecks.level("below-minimum-wage:2027-01-01", "BLOCK", Map.of("below-minimum-wage", "WARN")))
                .isEqualTo("WARN");
        assertThat(RunChecks.status(true, List.of())).isEqualTo("ERROR");
    }

    /** BR-PAY-111, decision PAY-P2-25: more than 2 salary accounts in People block the employee. */
    @Test
    void moreThanTwoSalaryAccountsBlock() {
        List<RunChecks.Finding> none = List.of();
        assertThat(RunChecks.withAccountLimit(none, 2, d("1000000"), Map.of())).isEmpty();
        List<RunChecks.Finding> f = RunChecks.withAccountLimit(none, 3, d("1000000"), Map.of());
        assertThat(f).extracting(RunChecks.Finding::code, RunChecks.Finding::severity)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(RunChecks.BANK_ACCOUNTS_ABOVE_LIMIT, "BLOCK"));
        assertThat(RunChecks.status(false, f)).isEqualTo("EXCEPTION");
        assertThat(RunChecks.withAccountLimit(none, 3, BigDecimal.ZERO, Map.of())).isEmpty();
        assertThat(RunChecks.withAccountLimit(none, 3, d("1000000"),
                Map.of(RunChecks.BANK_ACCOUNTS_ABOVE_LIMIT, "WARN"))).extracting(RunChecks.Finding::severity)
                .containsExactly("WARN");
    }

    /** BR-PAY-079, decision PAY-P2-35: retro of a reversed month already paid is a warning on the re-payment. */
    @Test
    void retroAlreadyPaidOnAReversedOriginWarns() {
        assertThat(RunChecks.retroPaidOnReversedOrigin(null, Map.of())).isEmpty();
        assertThat(RunChecks.retroPaidOnReversedOrigin(BigDecimal.ZERO, Map.of())).isEmpty();
        List<RunChecks.Finding> f = RunChecks.retroPaidOnReversedOrigin(d("1500000"), Map.of());
        assertThat(f).extracting(RunChecks.Finding::code, RunChecks.Finding::severity)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(RunChecks.RETRO_PAID_ON_REVERSED_ORIGIN, "WARN"));
        assertThat(f.get(0).message()).contains("1500000");
        assertThat(RunChecks.retroPaidOnReversedOrigin(d("1500000"),
                Map.of(RunChecks.RETRO_PAID_ON_REVERSED_ORIGIN, "BLOCK"))).extracting(RunChecks.Finding::severity)
                .containsExactly("BLOCK");
    }

    /** BR-PAY-022/024, decision PPL-Q1: a probation % in force after the probation end is a warning. */
    @Test
    void probationPayAfterTheProbationEndIsWarned() {
        LocalDate jan1 = LocalDate.of(2027, 1, 1);
        LocalDate jan31 = LocalDate.of(2027, 1, 31);
        LocalDate end = LocalDate.of(2027, 1, 14);
        SalaryTerms open = new SalaryTerms(LocalDate.of(2026, 11, 15), null, "GROSS", "MONTHLY", d("20000000"),
                null, null, d("85"), List.of());
        SalaryTerms closed = new SalaryTerms(LocalDate.of(2026, 11, 15), end.plusDays(1), "GROSS", "MONTHLY",
                d("20000000"), null, null, d("85"), List.of());
        SalaryTerms full = new SalaryTerms(end.plusDays(1), null, "GROSS", "MONTHLY", d("20000000"), null, null,
                null, List.of());
        assertThat(RunChecks.probationPayAfterEnd(List.of(open), end, jan1, jan31)).isTrue();
        // People split the line the day after the probation: nothing to warn
        assertThat(RunChecks.probationPayAfterEnd(List.of(closed, full), end, jan1, jan31)).isFalse();
        // the probation ends after the period, or is unknown
        assertThat(RunChecks.probationPayAfterEnd(List.of(open), jan31, jan1, jan31)).isFalse();
        assertThat(RunChecks.probationPayAfterEnd(List.of(open), null, jan1, jan31)).isFalse();

        CalcResult r = PayrollKernel.calculate(input());
        RunChecks.EmployeeFacts facts = new RunChecks.EmployeeFacts(true, null, true, true, false, true, null, true,
                end);
        List<RunChecks.Finding> f = RunChecks.employee(r, facts, RunChecks.Thresholds.DEFAULT, Map.of());
        assertThat(f).filteredOn(x -> x.code().equals(RunChecks.PROBATION_PAY_AFTER_END))
                .singleElement().satisfies(x -> {
                    assertThat(x.severity()).isEqualTo(RunChecks.WARN);
                    assertThat(x.message()).contains("2027-01-14");
                });
        assertThat(RunChecks.employee(r, facts, RunChecks.Thresholds.DEFAULT,
                Map.of(RunChecks.PROBATION_PAY_AFTER_END, "BLOCK")))
                .anyMatch(x -> x.code().equals(RunChecks.PROBATION_PAY_AFTER_END) && x.severity().equals("BLOCK"));
    }

    /** BR-PAY-013, decision PAY-P2-02: the default exchange-rate policy is a warning, never a blocker. */
    @Test
    void theDefaultExchangeRatePolicyIsWarned() {
        CalcResult r = PayrollKernel.calculate(input());
        RunChecks.EmployeeFacts facts = new RunChecks.EmployeeFacts(true, null, true, true, false, true, null, true,
                null, true);
        List<RunChecks.Finding> f = RunChecks.employee(r, facts, RunChecks.Thresholds.DEFAULT, Map.of());
        assertThat(f).filteredOn(x -> x.code().equals(RunChecks.FX_DEFAULT_POLICY)).singleElement()
                .satisfies(x -> assertThat(x.severity()).isEqualTo(RunChecks.WARN));
        assertThat(RunChecks.status(false, f)).isNotEqualTo("EXCEPTION");
        assertThat(RunChecks.employee(r, new RunChecks.EmployeeFacts(true, null, true, true, false, true, null, true),
                RunChecks.Thresholds.DEFAULT, Map.of())).noneMatch(x -> x.code().equals(RunChecks.FX_DEFAULT_POLICY));
    }

    @Test
    void changesAndFinalisationAdjustment() {
        CalcResult r = PayrollKernel.calculate(input());
        CalcResult adjusted = RunResults.withPitFinalisation(r, BigDecimal.ZERO, d("200000"));
        assertThat(adjusted.totals().net()).isEqualByComparingTo(r.totals().net().add(d("200000")));
        assertThat(adjusted.lines()).anyMatch(l -> l.code().equals(RunResults.PIT_FINALISATION)
                && l.amount().compareTo(d("-200000")) == 0);
        assertThat(RunResults.byComponent(adjusted.lines()).get(KernelCodes.NET_PAY))
                .isEqualByComparingTo(adjusted.totals().net());
        assertThat(RunResults.withPitFinalisation(r, null, null)).isSameAs(r);

        List<RunResults.Change> ch = RunResults.changes(Map.of("A", d("1"), "B", d("2")),
                Map.of("A", d("1"), "B", d("3"), "C", d("4")));
        assertThat(ch).extracting(RunResults.Change::kind).containsExactly("CHANGED", "ADDED");
        assertThat(RunResults.changes(null, Map.of("A", d("0")))).hasSize(1);
        assertThat(RunResults.changes(Map.of("A", d("5")), null)).singleElement()
                .satisfies(c -> assertThat(c.delta()).isEqualByComparingTo("-5"));
    }

    @Test
    void lifecycleAndTypes() {
        assertThat(RunLifecycle.allowed("APPROVED", "UNLOCKED")).isTrue();
        assertThat(RunLifecycle.allowed("PAID", "UNLOCKED")).isFalse();
        assertThat(RunLifecycle.allowed("CANCELLED", "DRAFT")).isFalse();
        assertThat(RunTypes.subtypeAllowed("BONUS", "TET_BONUS")).isTrue();
        assertThat(RunTypes.subtypeAllowed("REGULAR", "TET_BONUS")).isFalse();
        assertThat(RunTypes.consumesPitFinalisation("OFFCYCLE", RunTypes.PIT_FINALISATION_ADJ)).isTrue();
        assertThat(RunTypes.consumesPitFinalisation("BONUS", null)).isFalse();
        assertThat(RunTypes.inputsOnly("BONUS")).isTrue();
        assertThat(RunTypes.approvable("COMPARISON")).isFalse();
    }

    @Test
    void anInputsOnlyRunPaysOnlyItsInputsWithMonthCumulativePit() {
        CalcInput in = input();
        CalcInput bonusOnly = new CalcInput(in.period(), new CalcInput.Employee(in.employee().hireDate(), null,
                "RESIDENT", null, 1, true, Set.of(), "I", in.employee().attributes(), false, false, null), List.of(),
                List.of(), in.inputs(), Map.of("BONUS", in.components().get("BONUS")), in.legal(), null, null,
                in.pit());
        CalcResult r = PayrollKernel.calculate(bonusOnly);
        assertThat(r.totals().gross()).isEqualByComparingTo("3000000");
        assertThat(r.totals().employeeInsurance()).isZero();
        assertThat(r.lines()).noneMatch(l -> l.code().equals(KernelCodes.BASE_SALARY)
                && l.amount().signum() != 0);
    }
}

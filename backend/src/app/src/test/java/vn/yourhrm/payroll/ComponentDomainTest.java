package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.CalcSettings;
import vn.yourhrm.payroll.internal.domain.component.ComponentRules;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.PayslipSettings;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.VersionRules;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.ActivationPlan;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.Dated;
import vn.yourhrm.shared.common.error.ApiException;

/** BR-PAY-001 component rules, BR-PAY-004 effective dating, BR-PAY-012 rounding (pure domain). */
class ComponentDomainTest {

    static LocalDate d(String iso) {
        return LocalDate.parse(iso);
    }

    static BigDecimal n(String s) {
        return new BigDecimal(s);
    }

    static String problem(Runnable r) {
        try {
            r.run();
        } catch (ApiException e) {
            return e.code();
        }
        throw new AssertionError("no problem raised");
    }

    @Nested
    class Header {

        @Test
        void codesAreUpperCasedAndFollowTheDdlPattern() {
            assertThat(ComponentRules.code(" luong_co_ban ")).isEqualTo("LUONG_CO_BAN");
            assertThat(ComponentRules.code("PC2")).isEqualTo("PC2");
            assertThat(problem(() -> ComponentRules.code("1ABC"))).isEqualTo("invalid-component-code");
            assertThat(problem(() -> ComponentRules.code("A"))).isEqualTo("invalid-component-code");
            assertThat(problem(() -> ComponentRules.code("PC-AN"))).isEqualTo("invalid-component-code");
            assertThat(problem(() -> ComponentRules.code("A" + "B".repeat(40)))).isEqualTo("invalid-component-code");
            assertThat(problem(() -> ComponentRules.code(null))).isEqualTo("invalid-component-code");
        }

        @Test
        void typesAndNames() {
            assertThat(ComponentType.parse("employer_contribution")).isEqualTo(ComponentType.EMPLOYER_CONTRIBUTION);
            assertThat(problem(() -> ComponentType.parse("BONUS"))).isEqualTo("invalid-component-type");
            assertThat(problem(() -> ComponentRules.nameVi("  "))).isEqualTo("name-required");
            assertThat(ComponentRules.nameEn(" ")).isNull();
            assertThat(ComponentRules.status(null, "ACTIVE")).isEqualTo("ACTIVE");
            assertThat(problem(() -> ComponentRules.status("DELETED", "ACTIVE"))).isEqualTo("invalid-status");
        }
    }

    @Nested
    class Calculation {

        @Test
        void fixedNeedsAnAmountAndNothingElseTakesOne() {
            CalcSettings fixed = VersionRules.calc("fixed", null, n("730000.00"), null, null, null);
            assertThat(fixed.method()).isEqualTo(CalcMethod.FIXED);
            assertThat(fixed.defaultAmount()).isEqualByComparingTo("730000").hasToString("730000");
            assertThat(fixed.currencyCode()).isEqualTo("VND");
            assertThat(fixed.rounding()).isEqualTo(RoundingRule.DEFAULT);
            assertThat(problem(() -> VersionRules.calc("FIXED", null, null, null, null, null)))
                    .isEqualTo("default-amount-required");
            assertThat(problem(() -> VersionRules.calc("MANUAL", null, n("1"), null, null, null)))
                    .isEqualTo("default-amount-not-applicable");
            assertThat(VersionRules.calc("ATTENDANCE", null, null, null, null, null).defaultAmount()).isNull();
        }

        @Test
        void formulaNeedsAFormulaAndOnlyFormulaTakesOne() {
            UUID f = UUID.randomUUID();
            assertThat(VersionRules.calc("FORMULA", f, null, null, null, null).formulaId()).isEqualTo(f);
            assertThat(problem(() -> VersionRules.calc("FORMULA", null, null, null, null, null)))
                    .isEqualTo("formula-required");
            assertThat(problem(() -> VersionRules.calc("IMPORT", f, null, null, null, null)))
                    .isEqualTo("formula-not-applicable");
            assertThat(problem(() -> VersionRules.calc("EXCEL", null, null, null, null, null)))
                    .isEqualTo("invalid-calc-method");
        }

        @Test
        void amountsAreExactNonNegativeNumeric19x4() {
            assertThat(VersionRules.money(n("1.2300"))).hasToString("1.23");
            assertThat(VersionRules.money(n("5E+6"))).hasToString("5000000");
            assertThat(VersionRules.money(n("123456789012345.1234"))).isEqualByComparingTo("123456789012345.1234");
            assertThat(problem(() -> VersionRules.money(n("0.00001")))).isEqualTo("invalid-amount");
            assertThat(problem(() -> VersionRules.money(n("1234567890123456")))).isEqualTo("invalid-amount");
            assertThat(problem(() -> VersionRules.money(n("-1")))).isEqualTo("invalid-amount");
        }

        @Test
        void onlyVndInPhaseOne() {
            assertThat(VersionRules.calc("MANUAL", null, null, "vnd", null, null).currencyCode()).isEqualTo("VND");
            assertThat(problem(() -> VersionRules.calc("MANUAL", null, null, "USD", null, null)))
                    .isEqualTo("currency-not-supported");
        }
    }

    @Nested
    class Rounding {

        @Test
        void modesAndUnits() {
            assertThat(RoundingRule.of("half_up", n("1000")).apply(n("1234500"))).isEqualByComparingTo("1235000");
            assertThat(RoundingRule.of("HALF_UP", n("1000")).apply(n("1234499.99"))).isEqualByComparingTo("1234000");
            assertThat(RoundingRule.of("DOWN", n("100")).apply(n("1299.99"))).isEqualByComparingTo("1200");
            assertThat(RoundingRule.of("UP", n("10")).apply(n("1201"))).isEqualByComparingTo("1210");
            assertThat(RoundingRule.of("HALF_EVEN", n("1")).apply(n("2.5"))).isEqualByComparingTo("2");
            assertThat(RoundingRule.of("HALF_EVEN", n("1")).apply(n("3.5"))).isEqualByComparingTo("4");
            assertThat(RoundingRule.of(null, null)).isEqualTo(RoundingRule.DEFAULT);
            assertThat(RoundingRule.of("UP", n("1000.0000")).unit()).hasToString("1000");
        }

        @Test
        void unsupportedValuesAreRefused() {
            assertThat(problem(() -> RoundingRule.of("CEILING", null))).isEqualTo("invalid-rounding");
            assertThat(problem(() -> RoundingRule.of(null, n("5")))).isEqualTo("invalid-rounding");
            // 0.01 / 0.0001 are in the DDL for foreign-currency contracts (BR-PAY-013, Phase 2), not for VND
            assertThat(problem(() -> RoundingRule.of(null, n("0.01")))).isEqualTo("invalid-rounding");
        }
    }

    @Nested
    class Payslip {

        @Test
        void groupOrderAndVisibility() {
            assertThat(VersionRules.payslip(" thu_nhap ", null, null))
                    .isEqualTo(new PayslipSettings("THU_NHAP", 0, true));
            assertThat(VersionRules.payslip(null, 20, false)).isEqualTo(new PayslipSettings(null, 20, false));
            assertThat(problem(() -> VersionRules.payslip("THU NHAP", 1, true))).isEqualTo("invalid-payslip-group");
            assertThat(problem(() -> VersionRules.payslip(null, -1, true))).isEqualTo("invalid-display-order");
        }
    }

    @Nested
    class Timeline {

        final UUID a = UUID.randomUUID();
        final UUID b = UUID.randomUUID();
        final UUID c = UUID.randomUUID();

        Dated v(UUID id, String from, String to) {
            return new Dated(id, new EffectivePeriod(d(from), to == null ? null : d(to)));
        }

        @Test
        void periodsAreHalfOpen() {
            EffectivePeriod p = new EffectivePeriod(d("2027-01-01"), d("2027-02-01"));
            assertThat(p.contains(d("2027-01-01"))).isTrue();
            assertThat(p.contains(d("2027-01-31"))).isTrue();
            assertThat(p.contains(d("2027-02-01"))).isFalse();
            assertThat(p.overlaps(new EffectivePeriod(d("2027-02-01"), null))).isFalse();
            assertThat(p.overlaps(new EffectivePeriod(d("2026-01-01"), null))).isTrue();
            assertThat(problem(() -> new EffectivePeriod(d("2027-01-01"), d("2027-01-01"))))
                    .isEqualTo("invalid-period");
            assertThat(problem(() -> new EffectivePeriod(null, null))).isEqualTo("invalid-period");
        }

        @Test
        void resolvesTheVersionInForce() {
            List<Dated> active = List.of(v(a, "2026-01-01", "2027-01-01"), v(b, "2027-01-01", null));
            assertThat(VersionTimeline.inForce(active, d("2026-12-31"))).map(Dated::id).contains(a);
            assertThat(VersionTimeline.inForce(active, d("2027-01-01"))).map(Dated::id).contains(b);
            assertThat(VersionTimeline.inForce(active, d("2025-12-31"))).isEmpty();
        }

        @Test
        void activationWithoutOverlapIsAllowed() {
            ActivationPlan plan = VersionTimeline.planActivation(v(c, "2027-01-01", null),
                    List.of(v(a, "2026-01-01", "2027-01-01")), false);
            assertThat(plan.allowed()).isTrue();
            assertThat(plan.toClose()).isNull();
        }

        @Test
        void overlapsAreRefusedAndNamed() {
            ActivationPlan plan = VersionTimeline.planActivation(v(c, "2026-06-01", null),
                    List.of(v(b, "2027-01-01", null), v(a, "2026-01-01", "2027-01-01")), false);
            assertThat(plan.allowed()).isFalse();
            assertThat(plan.conflicts()).extracting(Dated::id).containsExactly(a, b);
        }

        @Test
        void anEarlierOpenEndedVersionCanBeEndedOnTheNewStart() {
            ActivationPlan plan = VersionTimeline.planActivation(v(c, "2027-01-01", null),
                    List.of(v(a, "2026-01-01", null)), true);
            assertThat(plan.allowed()).isTrue();
            assertThat(plan.toClose().id()).isEqualTo(a);
            // without the option it is a conflict
            assertThat(VersionTimeline.planActivation(v(c, "2027-01-01", null), List.of(v(a, "2026-01-01", null)),
                    false).allowed()).isFalse();
        }

        @Test
        void closingNeverAppliesToALaterOrBoundedVersion() {
            // the open-ended version starts on the same day: ending it would leave an empty period
            assertThat(VersionTimeline.planActivation(v(c, "2026-01-01", null), List.of(v(a, "2026-01-01", null)),
                    true).allowed()).isFalse();
            // a bounded version is never shortened
            assertThat(VersionTimeline.planActivation(v(c, "2026-06-01", null),
                    List.of(v(a, "2026-01-01", "2027-01-01")), true).allowed()).isFalse();
            // two overlaps are never resolved automatically
            assertThat(VersionTimeline.planActivation(v(c, "2026-06-01", null),
                    List.of(v(a, "2026-01-01", null), v(b, "2026-09-01", "2026-10-01")), true).allowed()).isFalse();
        }

        @Test
        void theCandidateItselfIsIgnored() {
            assertThat(VersionTimeline.planActivation(v(c, "2026-01-01", null), List.of(v(c, "2026-01-01", null)),
                    false).allowed()).isTrue();
        }
    }

    @Test
    void problemsAre422() {
        assertThatThrownBy(() -> ComponentRules.code("x")).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).status().value()).isEqualTo(422));
    }
}

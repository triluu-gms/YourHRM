package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.component.ApprovedRunGuard;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.CalcSettings;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.ConfigSnapshot;
import vn.yourhrm.payroll.internal.domain.component.ConfigSnapshot.Built;
import vn.yourhrm.payroll.internal.domain.component.ConfigSnapshot.Component;
import vn.yourhrm.payroll.internal.domain.component.ConfigSnapshot.FormulaVersion;
import vn.yourhrm.payroll.internal.domain.component.ConfigSnapshot.Version;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.PayslipSettings;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.RunUsage;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Bases;
import vn.yourhrm.payroll.internal.domain.component.VersionSpec;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.Dated;

/** BR-PAY-004 / US-PAY-011: version timeline, canonical configuration snapshot and the approved-run guard (pure). */
class ComponentVersioningTest {

    static LocalDate d(String iso) {
        return LocalDate.parse(iso);
    }

    static EffectivePeriod p(String from, String to) {
        return new EffectivePeriod(d(from), to == null ? null : d(to));
    }

    @Nested
    class Periods {

        @Test
        void coverageAndIntersection() {
            assertThat(p("2027-01-01", null).covers(p("2027-03-01", "2027-04-01"))).isTrue();
            assertThat(p("2027-01-01", "2027-03-15").covers(p("2027-03-01", "2027-04-01"))).isFalse();
            assertThat(p("2027-03-01", "2027-04-01").covers(p("2027-03-01", null))).isFalse();
            assertThat(p("2027-01-01", "2027-03-15").intersection(p("2027-03-01", "2027-04-01")))
                    .contains(p("2027-03-01", "2027-03-15"));
            assertThat(p("2027-01-01", null).intersection(p("2026-12-01", null))).contains(p("2027-01-01", null));
            assertThat(p("2027-01-01", "2027-02-01").intersection(p("2027-02-01", null))).isEmpty();
            assertThat(EffectivePeriod.ofInclusive(d("2027-01-01"), d("2027-01-31"))).isEqualTo(p("2027-01-01",
                    "2027-02-01"));
            assertThat(EffectivePeriod.ofDay(d("2027-01-31"))).isEqualTo(p("2027-01-31", "2027-02-01"));
        }

        @Test
        void aSuccessorTakesOverTheTailOfABoundedPredecessor() {
            UUID a = UUID.randomUUID();
            UUID c = UUID.randomUUID();
            // supersede of a bounded version: the successor ends where the predecessor ends
            var plan = VersionTimeline.planActivation(new Dated(c, p("2026-06-01", "2027-01-01")),
                    List.of(new Dated(a, p("2026-01-01", "2027-01-01"))), true);
            assertThat(plan.allowed()).isTrue();
            assertThat(plan.toClose().id()).isEqualTo(a);
            // ending earlier or later than the predecessor is still refused
            assertThat(VersionTimeline.planActivation(new Dated(c, p("2026-06-01", "2026-12-01")),
                    List.of(new Dated(a, p("2026-01-01", "2027-01-01"))), true).allowed()).isFalse();
            assertThat(VersionTimeline.planActivation(new Dated(c, p("2026-06-01", "2027-02-01")),
                    List.of(new Dated(a, p("2026-01-01", "2027-01-01"))), true).allowed()).isFalse();
        }
    }

    @Nested
    class Canonical {

        @Test
        void keysAreSortedNullsOmittedAndDecimalsPlainStrings() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("z", new BigDecimal("730000.0000"));
            m.put("a", new BigDecimal("7.3E+5"));
            m.put("n", null);
            m.put("m", List.of(new BigDecimal("0.50"), BigDecimal.ZERO.setScale(4), true, 3));
            m.put("d", d("2027-01-01"));
            m.put("s", "Lương \"cơ bản\"\n\\");
            assertThat(CanonicalJson.write(m)).isEqualTo(
                    "{\"a\":\"730000\",\"d\":\"2027-01-01\",\"m\":[\"0.5\",\"0\",true,3],"
                            + "\"s\":\"Lương \\\"cơ bản\\\"\\u000a\\\\\",\"z\":\"730000\"}");
        }

        @Test
        void sha256IsLowerCaseHex() {
            assertThat(CanonicalJson.sha256Hex("")).isEqualTo(
                    "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        }
    }

    @Nested
    class Snapshot {

        final UUID basicId = UUID.fromString("00000000-0000-7000-8000-000000000001");
        final UUID mealId = UUID.fromString("00000000-0000-7000-8000-000000000002");
        final UUID otId = UUID.fromString("00000000-0000-7000-8000-000000000003");
        final UUID formulaId = UUID.fromString("00000000-0000-7000-8000-0000000000f1");
        final Component basic = new Component(basicId, "LUONG_CO_BAN", "Lương cơ bản", "Basic salary",
                ComponentType.EARNING, false, false, "ACTIVE");
        final Component meal = new Component(mealId, "PC_AN_TRUA", "Phụ cấp ăn trưa", null, ComponentType.ALLOWANCE,
                true, false, "ACTIVE");
        final Component ot = new Component(otId, "TIEN_OT", "Tiền làm thêm", null, ComponentType.EARNING, false,
                false, "ACTIVE");
        final UUID basic1 = UUID.fromString("00000000-0000-7000-8000-000000000011");
        final UUID meal1 = UUID.fromString("00000000-0000-7000-8000-000000000021");
        final UUID meal2 = UUID.fromString("00000000-0000-7000-8000-000000000022");
        final UUID ot1 = UUID.fromString("00000000-0000-7000-8000-000000000031");

        VersionSpec fixed(EffectivePeriod period, String amount) {
            return new VersionSpec(period, new CalcSettings(CalcMethod.FIXED, null, new BigDecimal(amount), "VND",
                    RoundingRule.DEFAULT), new PayslipSettings("THU_NHAP", 10, true), TreatmentFlags.DEFAULT);
        }

        List<Version> versions() {
            return List.of(
                    new Version(basic1, basicId, fixed(p("2026-01-01", null), "10000000")),
                    new Version(meal1, mealId, fixed(p("2026-01-01", "2027-03-15"), "730000")),
                    new Version(meal2, mealId, fixed(p("2027-03-15", null), "900000")),
                    new Version(ot1, otId, new VersionSpec(p("2026-01-01", null),
                            new CalcSettings(CalcMethod.FORMULA, formulaId, null, "VND", RoundingRule.DEFAULT),
                            new PayslipSettings(null, 20, true), TreatmentFlags.DEFAULT)));
        }

        List<FormulaVersion> formulas() {
            return List.of(new FormulaVersion(UUID.fromString("00000000-0000-7000-8000-0000000000f2"), formulaId,
                    "OT_PAY", 1, p("2026-01-01", null), "HOURS * RATE * 1.5", "ab".repeat(32), "1.0"));
        }

        Built build(EffectivePeriod period, List<Version> versions) {
            return ConfigSnapshot.build(period, List.of(basic, meal, ot), versions, formulas());
        }

        @Test
        void sameInputsGiveTheSameHashWhateverTheirOrder() {
            Built a = build(p("2027-01-01", "2027-02-01"), versions());
            List<Version> shuffled = new ArrayList<>(versions());
            java.util.Collections.reverse(shuffled);
            Built b = ConfigSnapshot.build(p("2027-01-01", "2027-02-01"), List.of(ot, meal, basic), shuffled,
                    formulas());
            assertThat(b.sha256()).isEqualTo(a.sha256()).matches("^[0-9a-f]{64}$");
            assertThat(b.canonicalJson()).isEqualTo(a.canonicalJson());
            assertThat(a.componentCount()).isEqualTo(3);
            assertThat(a.versionCount()).isEqualTo(3);
            assertThat(a.canonicalJson()).startsWith("{\"components\":[{\"code\":\"LUONG_CO_BAN\"")
                    .contains("\"defaultAmount\":\"730000\"").contains("\"format\":\"pay.component-config/2\"")
                    .contains("\"code\":\"OT_PAY\"").doesNotContain("2027-02-01");
        }

        @Test
        void thePeriodIsNotInThePayloadSoUnchangedMonthsShareOneSnapshot() {
            assertThat(build(p("2027-01-01", "2027-02-01"), versions()).sha256())
                    .isEqualTo(build(p("2027-02-01", "2027-03-01"), versions()).sha256());
            // March has the mid-period change: two meal versions, another hash
            Built march = build(p("2027-03-01", "2027-04-01"), versions());
            assertThat(march.versionCount()).isEqualTo(4);
            assertThat(march.sha256()).isNotEqualTo(build(p("2027-02-01", "2027-03-01"), versions()).sha256());
            // April only has the new meal version
            Built april = build(p("2027-04-01", "2027-05-01"), versions());
            assertThat(april.canonicalJson()).contains(meal2.toString()).doesNotContain(meal1.toString());
        }

        @Test
        void anyAmountFlagOrSettingChangeGivesAnotherHash() {
            String base = build(p("2027-01-01", "2027-02-01"), versions()).sha256();
            List<UnaryOperator<VersionSpec>> changes = List.of(
                    s -> new VersionSpec(s.period(), new CalcSettings(s.calc().method(), null,
                            new BigDecimal("730001"), "VND", s.calc().rounding()), s.payslip(), s.flags()),
                    s -> new VersionSpec(s.period(), new CalcSettings(s.calc().method(), null,
                            s.calc().defaultAmount(), "VND", RoundingRule.of("HALF_UP", new BigDecimal("1000"))),
                            s.payslip(), s.flags()),
                    s -> new VersionSpec(s.period(), s.calc(), new PayslipSettings("THU_NHAP", 11, true), s.flags()),
                    s -> new VersionSpec(s.period(), s.calc(), s.payslip(), new TreatmentFlags(s.flags().pit(),
                            new Bases(true, false, false, false, false, false), s.flags().proration(),
                            s.flags().grossNet())),
                    s -> new VersionSpec(p("2026-01-01", "2027-03-16"), s.calc(), s.payslip(), s.flags()));
            for (UnaryOperator<VersionSpec> change : changes) {
                List<Version> changed = versions().stream()
                        .map(v -> v.id().equals(meal1) ? new Version(v.id(), v.componentId(), change.apply(v.spec()))
                                : v)
                        .toList();
                assertThat(build(p("2027-01-01", "2027-02-01"), changed).sha256()).isNotEqualTo(base);
            }
            // a trailing zero is not a change
            List<Version> sameAmount = versions().stream()
                    .map(v -> v.id().equals(meal1) ? new Version(v.id(), v.componentId(),
                            fixed(v.spec().period(), "730000.0000")) : v)
                    .toList();
            assertThat(build(p("2027-01-01", "2027-02-01"), sameAmount).sha256()).isEqualTo(base);
            // a renamed component is a different configuration too (payslip labels)
            Built renamed = ConfigSnapshot.build(p("2027-01-01", "2027-02-01"), List.of(new Component(basicId,
                    "LUONG_CO_BAN", "Lương chính", "Basic salary", ComponentType.EARNING, false, false, "ACTIVE"),
                    meal, ot), versions(), formulas());
            assertThat(renamed.sha256()).isNotEqualTo(base);
        }

        @Test
        void componentsWithoutAVersionInThePeriodAndUnreferencedFormulasAreLeftOut() {
            Built before = build(p("2025-01-01", "2025-02-01"), versions());
            assertThat(before.componentCount()).isZero();
            assertThat(before.canonicalJson()).isEqualTo(
                    "{\"components\":[],\"format\":\"pay.component-config/2\",\"formulas\":[],\"lookupTables\":[]}");
            Built noOt = build(p("2027-01-01", "2027-02-01"),
                    versions().stream().filter(v -> !v.id().equals(ot1)).toList());
            assertThat(noOt.canonicalJson()).doesNotContain("OT_PAY");
        }
    }

    @Nested
    class Guard {

        final RunUsage january = new RunUsage(UUID.randomUUID(), "PR-2027-01", "APPROVED", p("2027-01-01",
                "2027-02-01"));

        @Test
        void removingAUsedVersionIsRefused() {
            assertThat(ApprovedRunGuard.broken(p("2026-01-01", null), null, List.of(january)))
                    .containsExactly(january);
            assertThat(ApprovedRunGuard.broken(p("2026-01-01", null), null, List.of())).isEmpty();
        }

        @Test
        void endingAfterTheLastUsedDayIsAllowedEndingInsideIsNot() {
            EffectivePeriod v = p("2026-01-01", null);
            assertThat(ApprovedRunGuard.broken(v, v.endingOn(d("2027-02-01")), List.of(january))).isEmpty();
            assertThat(ApprovedRunGuard.broken(v, v.endingOn(d("2027-03-01")), List.of(january))).isEmpty();
            assertThat(ApprovedRunGuard.broken(v, v.endingOn(d("2027-01-31")), List.of(january)))
                    .containsExactly(january);
            assertThat(ApprovedRunGuard.broken(v, v.endingOn(d("2026-06-01")), List.of(january)))
                    .containsExactly(january);
        }

        @Test
        void aVersionUsedForPartOfThePeriodOnlyProtectsThatPart() {
            // the version ended mid-January; the run used it on 1..14 January
            EffectivePeriod v = p("2026-01-01", "2027-01-15");
            assertThat(ApprovedRunGuard.broken(v, v.endingOn(d("2027-01-15")), List.of(january))).isEmpty();
            assertThat(ApprovedRunGuard.broken(v, v.endingOn(d("2027-01-10")), List.of(january)))
                    .containsExactly(january);
        }

        @Test
        void theProtectedStatusesFollowD2() {
            assertThat(ApprovedRunGuard.PROTECTED_RUN_STATUSES).contains("SUBMITTED", "APPROVED", "PAID", "CLOSED")
                    .doesNotContain("DRAFT", "CALCULATED", "REJECTED", "CANCELLED");
        }
    }
}

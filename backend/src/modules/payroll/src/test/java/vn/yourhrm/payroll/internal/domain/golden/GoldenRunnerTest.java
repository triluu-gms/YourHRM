package vn.yourhrm.payroll.internal.domain.golden;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Outcome;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Verdict;

/** The golden runner's own mechanics (US-PAY-115): diffs to the dong, statuses, kernel range, draft packs. */
class GoldenRunnerTest {

    static final GoldenLegalPack PACK = new GoldenLegalPack("t", "test", GoldenLegalPack.exactValues(Map.ofEntries(
            Map.entry("INSURANCE.EE_RATE", Map.of("SI", "8", "HI", "1.5", "UI", "1")),
            Map.entry("INSURANCE.ER_RATE", Map.of("SI", "17", "HI", "3", "UI", "1", "OA_OD", "0.5")),
            Map.entry("INSURANCE.REFERENCE_LEVEL", "2340000"),
            Map.entry("INSURANCE.CAP_MULTIPLIER", Map.of("SI", "20", "HI", "20", "UI", "20")),
            Map.entry("INSURANCE.EXEMPT_NONWORK_DAYS", "14"),
            Map.entry("PIT.BRACKETS", List.of(Map.of("upTo", "5000000", "rate", "5"),
                    Map.of("upTo", "10000000", "rate", "10"), bracketOpen("15"))),
            Map.entry("PIT.DEDUCTION.SELF", "11000000"), Map.entry("PIT.DEDUCTION.DEPENDANT", "4400000"),
            Map.entry("salary.min_wage.monthly_by_region", Map.of("I", "4960000")))), List.of());

    static Map<String, Object> bracketOpen(String rate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("upTo", null);
        m.put("rate", rate);
        return m;
    }

    static Map<String, Object> doc(String status, String netExpected) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("id", "T-1");
        s.put("status", status);
        s.put("consultant_signoff", "pending");
        s.put("derivation", "by hand");
        if (!"active".equals(status)) {
            s.put("note", "why");
        }
        s.put("input", Map.of("period", Map.of("start", "2027-01-01", "end", "2027-01-31", "stdDays", "21"),
                "salaries", List.of(Map.of("base", "20000000"))));
        s.put("expect", Map.of("totals", Map.of("net", netExpected)));
        return Map.of("area", "TEST", "scenarios", List.of(s));
    }

    static GoldenScenario scenario(String status, String net) {
        return GoldenScenario.parseFile("t.yaml", doc(status, net)).getFirst();
    }

    @Test
    void aMatchingScenarioPassesDeterministically() {
        Outcome o = GoldenRunner.run(scenario("active", "17460000"), PACK, "1.0");
        assertThat(o.verdict()).isEqualTo(Verdict.PASS);
        assertThat(o.deterministic()).isTrue();
        assertThat(o.resultSha256()).hasSize(64);
    }

    @Test
    void aDifferenceIsReportedToTheDong() {
        Outcome o = GoldenRunner.run(scenario("active", "17460001"), PACK, "1.0");
        assertThat(o.verdict()).isEqualTo(Verdict.FAIL);
        assertThat(o.diffs()).singleElement().satisfies(d -> {
            assertThat(d.field()).isEqualTo("totals.net");
            assertThat(d.delta()).isEqualByComparingTo("-1");
        });
        GoldenReport r = new GoldenReport("1", "1.0", null, List.of(o));
        assertThat(r.passed()).isFalse();
        assertThat(r.render()).contains("T-1", "delta -1 VND");
    }

    @Test
    void pendingScenariosDoNotRunAndDisputedOnesNeverFail() {
        assertThat(GoldenRunner.run(scenario("pending", "1"), PACK, "1.0").verdict()).isEqualTo(Verdict.PENDING);
        Outcome d = GoldenRunner.run(scenario("disputed", "1"), PACK, "1.0");
        assertThat(d.verdict()).isEqualTo(Verdict.DISPUTED_RAN);
        assertThat(new GoldenReport("1", "1.0", null, List.of(d)).passed()).isTrue();
    }

    @Test
    void scenariosAreTaggedByKernelVersion() {
        Map<String, Object> doc = doc("active", "17460000");
        @SuppressWarnings("unchecked")
        Map<String, Object> s = new LinkedHashMap<>(((List<Map<String, Object>>) doc.get("scenarios")).getFirst());
        s.put("since", "1.2");
        s.put("until", "2.0");
        GoldenScenario sc = GoldenScenario.parseFile("t.yaml", Map.of("scenarios", List.of(s))).getFirst();
        assertThat(GoldenRunner.applies(sc, "1.0")).isFalse();
        assertThat(GoldenRunner.applies(sc, "1.10")).isTrue();
        assertThat(GoldenRunner.applies(sc, "2.0")).isFalse();
        assertThat(GoldenRunner.run(sc, PACK, "1.0").verdict()).isEqualTo(Verdict.SKIPPED_KERNEL);
    }

    @Test
    void aDraftPackThatChangesAValueTheScenarioReadsMarksItAffected() {
        GoldenScenario s = scenario("active", "17460000");
        LegalSource same = PACK.source();
        assertThat(GoldenRunner.run(s, PACK, same, "1.0").verdict()).isEqualTo(Verdict.PASS);
        LegalSource changed = (key, asOf) -> "PIT.DEDUCTION.SELF".equals(key) ? Optional.of(new BigDecimal(
                "15500000")) : PACK.value(key, asOf);
        Outcome o = GoldenRunner.run(s, PACK, changed, "1.0");
        assertThat(o.verdict()).isEqualTo(Verdict.AFFECTED);
        assertThat(o.legalChanged()).containsExactly("PIT.DEDUCTION.SELF@2027-01-31");
        LegalSource broken = (key, asOf) -> "PIT.BRACKETS".equals(key) ? Optional.empty() : PACK.value(key, asOf);
        Outcome b = GoldenRunner.run(s, PACK, broken, "1.0");
        assertThat(b.error()).isEqualTo("legal-parameter-missing");
        assertThat(b.verdict()).isEqualTo(Verdict.AFFECTED);

        // US-PAY-120: a calculation error under the draft blocks publication, a changed value only needs review
        GoldenReport r = new GoldenReport("1", "1.0", "v2", List.of(o, b));
        assertThat(r.blocking()).containsExactly(b);
        assertThat(r.render()).contains("Blocking publication of the draft: 1", "BLOCKING");
    }

    @Test
    void aDraftValueEqualToThePackInAnotherRepresentationIsNotAChange() {
        GoldenScenario s = scenario("active", "17460000");
        // LPS JSON gives Integer / Double / BigDecimal with a scale; the pack has exact text
        LegalSource json = (key, asOf) -> switch (key) {
            case "PIT.DEDUCTION.SELF" -> Optional.of(11000000);
            case "INSURANCE.EE_RATE" -> Optional.of(Map.of("SI", 8, "HI", 1.5, "UI", new BigDecimal("1.00")));
            case "INSURANCE.REFERENCE_LEVEL" -> Optional.of(2340000L);
            default -> PACK.value(key, asOf);
        };
        Outcome o = GoldenRunner.run(s, PACK, json, "1.0");
        assertThat(o.legalChanged()).isEmpty();
        assertThat(o.verdict()).isEqualTo(Verdict.PASS);
        assertThat(new GoldenReport("1", "1.0", "v2", List.of(o)).blocking()).isEmpty();
    }

    @Test
    void theFormatIsChecked() {
        Map<String, Object> noSignoff = new LinkedHashMap<>(Map.of("id", "X", "derivation", "d",
                "expect", Map.of("totals", Map.of("net", "1"))));
        assertThatThrownBy(() -> GoldenScenario.parseFile("t.yaml", Map.of("scenarios", List.of(noSignoff))))
                .isInstanceOf(GoldenFormatException.class).hasMessageContaining("consultant_signoff");
        Map<String, Object> unknown = new LinkedHashMap<>(noSignoff);
        unknown.put("consultant_signoff", "pending");
        unknown.put("target", "BONUS");
        assertThatThrownBy(() -> GoldenScenario.parseFile("t.yaml", Map.of("scenarios", List.of(unknown))))
                .isInstanceOf(GoldenFormatException.class).hasMessageContaining("unknown target");
    }

    static GoldenScenario special(String target, Map<String, Object> input, Map<String, Object> expect,
            Map<String, Object> legal) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("id", "S-1");
        s.put("target", target);
        s.put("consultant_signoff", "pending");
        s.put("derivation", "by hand");
        s.put("legal", legal);
        s.put("input", input);
        s.put("expect", expect);
        return GoldenScenario.parseFile("t.yaml", Map.of("area", "TEST", "scenarios", List.of(s))).getFirst();
    }

    @Test
    void aRetroScenarioRecalculatesTheOriginPeriodAndPaysTheDeltaInThePaymentPeriod() {
        Map<String, Object> input = Map.of(
                "period", Map.of("start", "2027-01-01", "end", "2027-01-31", "stdDays", "21"),
                "originPeriod", Map.of("start", "2027-01-01", "end", "2027-01-31"),
                "paymentPeriod", Map.of("start", "2027-02-01", "end", "2027-02-28", "stdDays", "20"),
                "paidWith", "20000000", "knownNow", "24000000");
        Outcome ok = GoldenRunner.run(special("RETRO", input, Map.of(
                "retroLines", Map.of("BASE_SALARY", "4000000", "SI_EE", "320000"),
                "siAdjustmentMonth", "2027-01", "pitMonth", "2027-02", "exceptions", List.of()), Map.of()),
                PACK, "1.0");
        assertThat(ok.diffs()).isEmpty();
        assertThat(ok.verdict()).isEqualTo(Verdict.PASS);
        Outcome wrong = GoldenRunner.run(special("RETRO", input, Map.of("retroLines", Map.of("HI_EE", "60001")),
                Map.of()), PACK, "1.0");
        assertThat(wrong.verdict()).isEqualTo(Verdict.FAIL);
        assertThat(wrong.diffs()).singleElement().satisfies(d -> assertThat(d.delta()).isEqualByComparingTo("-1"));
    }

    @Test
    void aSeveranceScenarioReadsItsLegalValuesAndSplitsThePit() {
        Map<String, Object> input = Map.of("kind", "SEVERANCE", "endDate", "2027-01-31",
                "serviceMonthsNotCovered", "40", "average6m", "18000000", "paid", "35000000");
        Map<String, Object> expect = Map.of("serviceYears", "3.5", "months", "1.75", "amount", "31500000",
                "pitExempt", "31500000", "taxable", "3500000");
        Outcome missing = GoldenRunner.run(special("SEVERANCE", input, expect, Map.of()), PACK, "1.0");
        assertThat(missing.verdict()).isEqualTo(Verdict.FAIL);
        assertThat(missing.error()).contains("LABOUR.SEVERANCE");
        Outcome ok = GoldenRunner.run(special("SEVERANCE", input, expect, Map.of(
                "LABOUR.SEVERANCE.MONTHS_PER_YEAR", "0.5", "LABOUR.SEVERANCE.HALF_YEAR_MONTHS", "6",
                "LABOUR.SEVERANCE.BASIS_MONTHS", "6")), PACK, "1.0");
        assertThat(ok.diffs()).isEmpty();
        assertThat(ok.verdict()).isEqualTo(Verdict.PASS);
    }
}

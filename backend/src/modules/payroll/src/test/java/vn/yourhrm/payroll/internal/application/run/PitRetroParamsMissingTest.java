package vn.yourhrm.payroll.internal.application.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.run.RunChecks;

/**
 * PAY-P2-19 (BR-PAY-064): under ORIGIN_MONTH, retro pay whose origin month lacks legal values is taxed in the payment
 * month and the employee gets a WARN exception (the tenant may raise it to BLOCK or turn it OFF).
 */
class PitRetroParamsMissingTest {

    static Map<String, Object> retroCase(String missing) {
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("caseId", "00000000-0000-7000-8000-000000000001");
        if (missing != null) {
            h.put(RetroPay.PIT_RETRO_PARAMS_MISSING, missing);
        }
        return h;
    }

    @Test
    void theHeaderListsTheOriginMonthsOnce() {
        Object header = List.of(retroCase("2027-01-01"), retroCase(null), retroCase("2026-12-01"),
                retroCase("2027-01-01"));
        assertThat(RetroPay.pitRetroParamsMissing(header)).containsExactly("2026-12-01", "2027-01-01");
        assertThat(RetroPay.pitRetroParamsMissing(null)).isEmpty();
        assertThat(RetroPay.pitRetroParamsMissing(List.of(retroCase(null)))).isEmpty();
    }

    @Test
    void oneWarnFindingByDefaultConfigurable() {
        List<RunChecks.Finding> f = RunChecks.pitRetroOriginParamsMissing(List.of("2026-12-01", "2027-01-01"),
                Map.of());
        assertThat(f).singleElement().satisfies(x -> {
            assertThat(x.code()).isEqualTo(RunChecks.PIT_RETRO_ORIGIN_PARAMS_MISSING);
            assertThat(x.severity()).isEqualTo(RunChecks.WARN);
            assertThat(x.message()).contains("2026-12, 2027-01", "payment month");
        });
        assertThat(RunChecks.status(false, f)).isEqualTo("WARNING");
        assertThat(RunChecks.pitRetroOriginParamsMissing(List.of("2027-01-01"),
                Map.of(RunChecks.PIT_RETRO_ORIGIN_PARAMS_MISSING, RunChecks.BLOCK)))
                .singleElement().extracting(RunChecks.Finding::severity).isEqualTo(RunChecks.BLOCK);
        assertThat(RunChecks.pitRetroOriginParamsMissing(List.of("2027-01-01"),
                Map.of(RunChecks.PIT_RETRO_ORIGIN_PARAMS_MISSING, RunChecks.OFF))).isEmpty();
        assertThat(RunChecks.pitRetroOriginParamsMissing(List.of(), Map.of())).isEmpty();
    }
}

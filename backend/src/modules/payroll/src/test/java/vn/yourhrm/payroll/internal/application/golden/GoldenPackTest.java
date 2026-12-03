package vn.yourhrm.payroll.internal.application.golden;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import vn.yourhrm.payroll.internal.domain.golden.GoldenPack;
import vn.yourhrm.payroll.internal.domain.golden.GoldenReport;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Outcome;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Verdict;
import vn.yourhrm.payroll.internal.domain.golden.GoldenScenario;

/**
 * The golden pack in CI (US-PAY-115, NFR-PAY-008): every scenario of {@code vn/yourhrm/payroll/golden} on the current
 * kernel version, one dynamic test per scenario (PENDING and out-of-range scenarios are reported, not run), the whole
 * pack run twice with identical result hashes (NFR-PAY-002/003), and the report written to
 * {@code build/reports/golden/golden-report.txt}.
 */
class GoldenPackTest {

    static final GoldenPack PACK = GoldenPackLoader.load();
    static final String KERNEL = GoldenPackLoader.kernelVersion();

    @TestFactory
    Stream<DynamicNode> scenarios() {
        Map<String, List<GoldenScenario>> byFile = PACK.scenarios().stream()
                .collect(Collectors.groupingBy(GoldenScenario::file, TreeMap::new, Collectors.toList()));
        return byFile.entrySet().stream().map(e -> DynamicContainer.dynamicContainer(e.getKey(),
                e.getValue().stream().map(s -> DynamicTest.dynamicTest(s.id() + " " + s.title(),
                        URI.create("classpath:" + GoldenPackLoader.ROOT + s.file()), () -> check(s)))));
    }

    private static void check(GoldenScenario s) {
        Outcome o = GoldenRunner.run(s, PACK.legalPacks().get(s.legalPack()), KERNEL);
        org.junit.jupiter.api.Assumptions.assumeTrue(o.verdict() != Verdict.PENDING,
                () -> "PENDING: " + s.note());
        org.junit.jupiter.api.Assumptions.assumeTrue(o.verdict() != Verdict.SKIPPED_KERNEL,
                () -> "not for kernel " + KERNEL);
        assertThat(o.deterministic()).as("%s: identical hash on run, recording run and snapshot replay", s.id())
                .isTrue();
        if (o.verdict() == Verdict.DISPUTED_RAN) {
            org.junit.jupiter.api.Assumptions.abort("DISPUTED: " + s.note() + " diffs: " + o.diffs());
        }
        assertThat(o.diffs()).as("%s %s (%s)", s.id(), s.title(), s.file()).isEmpty();
        assertThat(o.verdict()).isEqualTo(Verdict.PASS);
    }

    @Test
    void everyScenarioAwaitsTheConsultantAndShowsItsDerivation() {
        assertThat(PACK.scenarios()).isNotEmpty();
        assertThat(PACK.scenarios()).allSatisfy(s -> {
            assertThat(s.consultantSignoff()).as(s.id()).isEqualTo("pending");
            assertThat(s.derivation()).as(s.id()).isNotBlank();
        });
    }

    @Test
    void theWholePackRunsTwiceWithIdenticalHashesAndWritesTheReport() throws IOException {
        GoldenReport first = PACK.run(KERNEL);
        GoldenReport second = PACK.run(KERNEL);
        Function<GoldenReport, Map<String, String>> hashes = r -> r.outcomes().stream()
                .filter(o -> o.resultSha256() != null)
                .collect(Collectors.toMap(o -> o.scenario().id(), Outcome::resultSha256, (a, b) -> a, TreeMap::new));
        assertThat(hashes.apply(first)).isNotEmpty().isEqualTo(hashes.apply(second));
        Path dir = Path.of("build", "reports", "golden");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("golden-report.txt"), first.render(), StandardCharsets.UTF_8);
        assertThat(first.passed()).as(first.render()).isTrue();
    }
}

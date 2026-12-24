package vn.yourhrm.payroll.internal.domain.costalloc;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator.Allocation;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator.Basis;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator.Share;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator.Target;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.ResultLine;

/** BR-PAY-114: cost allocation shares and the GL split, whole VND adding up to the cost. */
class CostAllocatorTest {

    static final UUID CC1 = UUID.randomUUID();
    static final UUID CC2 = UUID.randomUUID();
    static final UUID CC3 = UUID.randomUUID();
    static final UUID DEF = UUID.randomUUID();

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void percentSharesAddUpToTheCostWithTheDifferenceOnTheLargest() {
        Allocation a = CostAllocator.allocate(d("10000000"), Basis.PERCENT, List.of(
                new Target(CC1, null, d("33.3333")), new Target(CC2, null, d("33.3333")),
                new Target(CC3, null, d("33.3334"))), DEF);
        assertThat(a.shares()).extracting(Share::amount).map(BigDecimal::longValue)
                .containsExactly(3333330L, 3333330L, 3333340L);
        assertThat(a.shares().stream().map(Share::amount).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("10000000");
        assertThat(a.note()).isNull();
    }

    @Test
    void projectTimeSharesByHoursAndTheDefaultWithoutHours() {
        Allocation a = CostAllocator.allocate(d("1000"), Basis.PROJECT_TIME, List.of(new Target(null, "PRJ-A", d("1")),
                new Target(null, "PRJ-B", d("2"))), DEF);
        assertThat(a.shares()).extracting(Share::amount).map(BigDecimal::longValue).containsExactly(333L, 667L);
        assertThat(a.shares()).extracting(Share::projectCode).containsExactly("PRJ-A", "PRJ-B");
        assertThat(a.shares()).extracting(Share::pct).map(BigDecimal::toPlainString)
                .containsExactly("33.3333", "66.6667");

        Allocation none = CostAllocator.allocate(d("1000"), Basis.PROJECT_TIME, List.of(), DEF);
        assertThat(none.shares()).singleElement().satisfies(s -> {
            assertThat(s.basis()).isEqualTo(Basis.DEFAULT_ASSIGNMENT);
            assertThat(s.costCentreId()).isEqualTo(DEF);
        });
        assertThat(none.note()).isEqualTo("no-project-hours");
        assertThat(CostAllocator.allocate(d("1000"), null, List.of(), null).shares()).isEmpty();
    }

    @Test
    void percentSplitsAreChecked() {
        assertThat(CostAllocator.checkPercent(List.of(new Target(CC1, null, d("60")), new Target(CC2, null,
                d("40"))))).isNull();
        assertThat(CostAllocator.checkPercent(List.of(new Target(CC1, null, d("60"))))).isEqualTo("splits-not-100");
        assertThat(CostAllocator.checkPercent(List.of(new Target(CC1, null, d("50")), new Target(CC1, null,
                d("50"))))).isEqualTo("duplicate-split");
        assertThat(CostAllocator.checkPercent(List.of(new Target(null, null, d("100")))))
                .isEqualTo("split-target-required");
    }

    /** PAY-P2-07: projects are ERP project codes, 1..50 characters. */
    @Test
    void projectCodesAreChecked() {
        assertThat(CostAllocator.projectCode("  PRJ-01 ")).isEqualTo("PRJ-01");
        assertThat(CostAllocator.projectCode("   ")).isNull();
        assertThat(CostAllocator.validProjectCode("PRJ-01")).isTrue();
        assertThat(CostAllocator.validProjectCode("Dự án 2027/01_A.1")).isTrue();
        assertThat(CostAllocator.validProjectCode("-PRJ")).isFalse();
        assertThat(CostAllocator.validProjectCode("PRJ;DROP")).isFalse();
        assertThat(CostAllocator.validProjectCode("P".repeat(50))).isTrue();
        assertThat(CostAllocator.validProjectCode("P".repeat(51))).isFalse();
        assertThat(CostAllocator.checkPercent(List.of(new Target(null, "PRJ-01", d("60")), new Target(CC1, null,
                d("40"))))).isNull();
        assertThat(CostAllocator.checkPercent(List.of(new Target(null, "PRJ,01", d("100")))))
                .isEqualTo("invalid-project-code");
    }

    @Test
    void glCostLinesAreSplitOtherLinesStay() {
        UUID emp = UUID.randomUUID();
        List<ResultLine> lines = List.of(new ResultLine(emp, "BASE", "EARNING", d("1001"), null, DEF, null),
                new ResultLine(emp, "PIT", "TAX", d("50"), null, DEF, null));
        List<ResultLine> out = GlCostSplit.split(lines, Map.of(emp, List.of(
                new GlCostSplit.Share(CC1, null, d("50")), new GlCostSplit.Share(CC2, "DA-2027/01", d("50")))));
        assertThat(out).hasSize(3);
        assertThat(out.get(0).amount().add(out.get(1).amount())).isEqualByComparingTo("1001");
        assertThat(out.get(1).projectCode()).isEqualTo("DA-2027/01");
        assertThat(out.get(2).kind()).isEqualTo("TAX");
        assertThat(GlCostSplit.split(lines, Map.of())).isSameAs(lines);
    }
}

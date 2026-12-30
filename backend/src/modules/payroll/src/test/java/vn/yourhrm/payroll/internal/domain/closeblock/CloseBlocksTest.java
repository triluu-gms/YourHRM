package vn.yourhrm.payroll.internal.domain.closeblock;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks.Outcome;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks.Rule;

/** BR-PAY-080: effective rules, tolerance and outcome of the close blockers. */
class CloseBlocksTest {

    static final UUID LE = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    static final UUID OTHER = UUID.fromString("018f0000-0000-7000-8000-000000000002");

    static Rule rule(UUID le, String code, String level, int max) {
        return new Rule(UUID.randomUUID(), le, code, level, max, null, 0);
    }

    @Test
    void nothingConfiguredPassesWithoutFindings() {
        Outcome o = CloseBlocks.evaluate(Map.of(), Map.of(CloseBlocks.BANK_FILE_MISSING, 1));
        assertThat(o.outcome()).isEqualTo(CloseBlocks.PASSED);
        assertThat(o.findings()).isEmpty();
    }

    @Test
    void aLegalEntityRowWinsOverTheTenantRow() {
        List<Rule> rows = List.of(rule(null, CloseBlocks.BANK_FILE_MISSING, "BLOCK", 0),
                rule(LE, CloseBlocks.BANK_FILE_MISSING, "WARN", 0),
                rule(OTHER, CloseBlocks.GL_NOT_EXPORTED, "BLOCK", 0),
                rule(null, CloseBlocks.UNRESOLVED_EXCEPTIONS, "OFF", 0));
        Map<String, Rule> eff = CloseBlocks.effective(rows, LE);
        assertThat(eff.get(CloseBlocks.BANK_FILE_MISSING).level()).isEqualTo("WARN");
        assertThat(eff).doesNotContainKey(CloseBlocks.GL_NOT_EXPORTED);
        assertThat(CloseBlocks.active(eff)).containsExactly(CloseBlocks.BANK_FILE_MISSING);
        assertThat(CloseBlocks.effective(rows, OTHER).get(CloseBlocks.BANK_FILE_MISSING).level()).isEqualTo("BLOCK");
    }

    @Test
    void aRuleFiresAboveItsToleranceAndTheWorstLevelDecides() {
        Map<String, Rule> rules = CloseBlocks.effective(List.of(
                rule(null, CloseBlocks.BANK_FILE_MISSING, "BLOCK", 0),
                rule(null, CloseBlocks.UNRESOLVED_EXCEPTIONS, "WARN", 2),
                rule(null, CloseBlocks.BANK_ACCOUNT_MISSING, "BLOCK", 3)), LE);

        Outcome ok = CloseBlocks.evaluate(rules, Map.of(CloseBlocks.UNRESOLVED_EXCEPTIONS, 2,
                CloseBlocks.BANK_ACCOUNT_MISSING, 3));
        assertThat(ok.outcome()).isEqualTo(CloseBlocks.PASSED);
        assertThat(ok.findings()).hasSize(3).noneMatch(CloseBlocks.Finding::fired);

        Outcome warned = CloseBlocks.evaluate(rules, Map.of(CloseBlocks.UNRESOLVED_EXCEPTIONS, 3));
        assertThat(warned.outcome()).isEqualTo(CloseBlocks.WARNED);
        assertThat(warned.blocked()).isFalse();

        Outcome blocked = CloseBlocks.evaluate(rules, Map.of(CloseBlocks.UNRESOLVED_EXCEPTIONS, 3,
                CloseBlocks.BANK_FILE_MISSING, 1));
        assertThat(blocked.blocked()).isTrue();
        assertThat(blocked.findings()).filteredOn(CloseBlocks.Finding::fired)
                .extracting(CloseBlocks.Finding::code)
                .containsExactly(CloseBlocks.BANK_FILE_MISSING, CloseBlocks.UNRESOLVED_EXCEPTIONS);
    }

    @Test
    void everyRuleHasASuggestedLevel() {
        assertThat(CloseBlocks.SUGGESTED.keySet()).containsExactlyInAnyOrderElementsOf(CloseBlocks.CODES);
    }
}

package vn.yourhrm.payroll.internal.domain.golden;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Diff;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Outcome;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Verdict;

/**
 * The outcome of a golden pack run (US-PAY-115): counts per verdict and area, every difference to the dong, the
 * pending and disputed scenarios and, for a draft legal pack (US-PAY-120), the scenarios it affects.
 *
 * @param draft the draft legal pack the run read, null for the assumed packs
 */
public record GoldenReport(String packVersion, String kernelVersion, String draft, List<Outcome> outcomes) {

    public GoldenReport {
        outcomes = List.copyOf(outcomes);
    }

    public Map<Verdict, Integer> counts() {
        Map<Verdict, Integer> m = new EnumMap<>(Verdict.class);
        for (Verdict v : Verdict.values()) {
            m.put(v, 0);
        }
        outcomes.forEach(o -> m.merge(o.verdict(), 1, Integer::sum));
        return m;
    }

    /** Per area: verdict counts. */
    public Map<String, Map<Verdict, Integer>> byArea() {
        Map<String, Map<Verdict, Integer>> m = new TreeMap<>();
        outcomes.forEach(o -> m.computeIfAbsent(o.scenario().area(), a -> new EnumMap<>(Verdict.class))
                .merge(o.verdict(), 1, Integer::sum));
        return m;
    }

    public List<Outcome> failures() {
        return outcomes.stream().filter(o -> o.verdict() == Verdict.FAIL).toList();
    }

    public List<Outcome> with(Verdict v) {
        return outcomes.stream().filter(o -> o.verdict() == v).toList();
    }

    /** Every scenario that ran was deterministic (NFR-PAY-002/003). */
    public boolean deterministic() {
        return outcomes.stream().allMatch(Outcome::deterministic);
    }

    /** No ACTIVE scenario failed (pending, disputed and affected scenarios never fail a run). */
    public boolean passed() {
        return failures().isEmpty() && deterministic();
    }

    /**
     * The outcomes that block publishing a draft legal pack (US-PAY-120, P17-02): an ACTIVE scenario whose values
     * the draft leaves unchanged and that no longer matches (FAIL), a non-deterministic run, or a scenario the draft
     * reaches that no longer calculates at all (e.g. {@code legal-parameter-missing}) when it does not expect an
     * error. AFFECTED scenarios that calculate are not blocking: their expected values assume the old pack, the
     * consultant reviews them before signing the pack off.
     */
    public List<Outcome> blocking() {
        return outcomes.stream().filter(o -> o.verdict() == Verdict.FAIL || !o.deterministic()
                || (o.verdict() == Verdict.AFFECTED && o.error() != null && !o.scenario().expect().containsKey("error")))
                .toList();
    }

    /** A plain-text report for CI logs and reviewers. */
    public String render() {
        StringBuilder b = new StringBuilder();
        b.append("Golden pack ").append(packVersion).append(" on kernel ").append(kernelVersion);
        if (draft != null) {
            b.append(" against draft legal pack ").append(draft);
        }
        b.append('\n').append("Verdicts: ").append(counts()).append('\n');
        byArea().forEach((a, c) -> b.append("  ").append(a).append(": ").append(c).append('\n'));
        b.append("Deterministic replay: ").append(deterministic() ? "yes" : "NO").append('\n');
        if (draft != null) {
            b.append("Blocking publication of the draft: ").append(blocking().size()).append('\n');
            section(b, "BLOCKING (calculation error under the draft)", blocking().stream()
                    .filter(o -> o.verdict() == Verdict.AFFECTED).toList(), true);
        }
        section(b, "FAILED", failures(), true);
        section(b, "AFFECTED by the draft legal pack (new expected values and consultant sign-off needed)",
                with(Verdict.AFFECTED), true);
        section(b, "DISPUTED (ran, not enforced)", with(Verdict.DISPUTED_RAN), true);
        section(b, "PENDING (not run: feature not in the kernel yet)", with(Verdict.PENDING), false);
        long unsigned = outcomes.stream().filter(o -> !"validated".equals(o.scenario().consultantSignoff())).count();
        b.append("Consultant sign-off pending on ").append(unsigned).append(" of ").append(outcomes.size())
                .append(" scenarios (NFR-PAY-008)\n");
        return b.toString();
    }

    private static void section(StringBuilder b, String title, List<Outcome> list, boolean diffs) {
        if (list.isEmpty()) {
            return;
        }
        b.append('\n').append(title).append(" (").append(list.size()).append("):\n");
        for (Outcome o : list) {
            GoldenScenario s = o.scenario();
            b.append("  ").append(s.id()).append(" [").append(s.file()).append("] ").append(s.title()).append('\n');
            if (s.note() != null) {
                b.append("      note: ").append(s.note().replace('\n', ' ')).append('\n');
            }
            if (!o.legalChanged().isEmpty()) {
                b.append("      changed legal values: ").append(o.legalChanged()).append('\n');
            }
            if (diffs) {
                for (Diff d : o.diffs()) {
                    b.append("      ").append(d.field()).append(": expected ").append(d.expected()).append(", got ")
                            .append(d.actual());
                    if (d.delta() != null) {
                        b.append(" (delta ").append(d.delta().toPlainString()).append(" VND)");
                    }
                    b.append('\n');
                }
            }
        }
    }
}

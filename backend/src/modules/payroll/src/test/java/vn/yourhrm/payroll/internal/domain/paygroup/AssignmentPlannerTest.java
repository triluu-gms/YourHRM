package vn.yourhrm.payroll.internal.domain.paygroup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Cancel;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Change;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Insert;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Replace;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Reshape;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Span;
import vn.yourhrm.shared.common.error.ApiException;

/** BR-PAY-085 / US-PAY-021: placing assignment spans (one pay group per employment and date) and rule resolution. */
class AssignmentPlannerTest {

    static final UUID A = UUID.randomUUID();
    static final UUID B = UUID.randomUUID();
    static final UUID LE = UUID.randomUUID();

    static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    static Span row(UUID group, String from, String to) {
        return new Span(UUID.randomUUID(), group, d(from), to == null ? null : d(to), "RULE", null, null);
    }

    static Span manual(UUID group, String from, String to) {
        return new Span(null, group, d(from), to == null ? null : d(to), "MANUAL", null, "TRANSFER");
    }

    @Test
    void anOpenRowIsShortenedAndTheNewOneInserted() {
        Span open = row(A, "2027-01-01", null);
        List<Change> c = AssignmentPlanner.place(List.of(open), manual(B, "2027-03-01", null));
        assertThat(c).hasSize(2);
        assertThat(c.get(0)).isEqualTo(new Reshape(open, new Span(open.id(), A, d("2027-01-01"), d("2027-03-01"),
                "RULE", null, null)));
        assertThat(((Insert) c.get(1)).row().payGroupId()).isEqualTo(B);
        assertThat(((Insert) c.get(1)).row().to()).isNull();
    }

    @Test
    void aRowAroundTheSpanIsSplitAndItsTailKept() {
        Span open = row(A, "2027-01-01", null);
        List<Change> c = AssignmentPlanner.place(List.of(open), manual(B, "2027-03-01", "2027-05-01"));
        assertThat(c).hasSize(3);
        assertThat(((Reshape) c.get(0)).after().to()).isEqualTo(d("2027-03-01"));
        assertThat(((Insert) c.get(1)).row().from()).isEqualTo(d("2027-03-01"));
        Span tail = ((Insert) c.get(2)).row();
        assertThat(tail.payGroupId()).isEqualTo(A);
        assertThat(tail.from()).isEqualTo(d("2027-05-01"));
        assertThat(tail.to()).isNull();
        assertThat(tail.source()).isEqualTo("RULE");
    }

    @Test
    void coveredRowsAreReusedThenCancelledAndALaterRowMoves() {
        Span first = row(A, "2027-02-01", "2027-03-01");
        Span second = row(A, "2027-03-01", "2027-04-01");
        Span later = row(A, "2027-04-01", null);
        List<Change> c = AssignmentPlanner.place(List.of(first, second, later),
                manual(B, "2027-01-15", "2027-04-15"));
        assertThat(c).containsExactly(new Cancel(second),
                new Reshape(later, new Span(later.id(), A, d("2027-04-15"), null, "RULE", null, null)),
                new Replace(first, new Span(first.id(), B, d("2027-01-15"), d("2027-04-15"), "MANUAL", null,
                        "TRANSFER")));
    }

    @Test
    void theSameValuesChangeNothing() {
        Span existing = new Span(UUID.randomUUID(), A, d("2027-01-01"), null, "RULE", null, null);
        assertThat(AssignmentPlanner.place(List.of(existing), new Span(null, A, d("2027-01-01"), null, "RULE", null,
                null))).isEmpty();
    }

    @Test
    void terminationEndsTheRowsTheDayAfter() {
        Span first = row(A, "2027-01-01", "2027-06-01");
        Span second = row(B, "2027-06-01", null);
        Span future = row(A, "2027-09-01", null);
        List<Change> c = AssignmentPlanner.endAt(List.of(first, second, future), d("2027-07-16"));
        assertThat(c).containsExactly(new Reshape(second, new Span(second.id(), B, d("2027-06-01"),
                d("2027-07-16"), "RULE", null, null)), new Cancel(future));
    }

    @Test
    void gapsAndCoveringRows() {
        Span first = row(A, "2027-01-01", "2027-03-01");
        Span later = row(B, "2027-05-01", null);
        assertThat(AssignmentPlanner.covering(List.of(first, later), d("2027-02-28"))).contains(first);
        assertThat(AssignmentPlanner.covering(List.of(first, later), d("2027-03-01"))).isEmpty();
        assertThat(AssignmentPlanner.nextStart(List.of(first, later), d("2027-03-01"))).isEqualTo(d("2027-05-01"));
        assertThatThrownBy(() -> row(A, "2027-03-01", "2027-03-01")).isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------------------------------ rules

    static PayGroupRule rule(UUID group, String worker, String category, UUID location, int priority) {
        return new PayGroupRule(UUID.randomUUID(), group, LE, worker, category, location, priority, d("2027-01-01"),
                null, "ACTIVE");
    }

    @Test
    void theLowestMatchingPriorityWins() {
        UUID hcm = UUID.randomUUID();
        PayGroupRule office = rule(A, null, "OFFICE", null, 100);
        PayGroupRule factory = rule(B, null, "FACTORY", null, 100);
        PayGroupRule hcmOffice = rule(B, null, "OFFICE", hcm, 10);
        List<PayGroupRule> rules = List.of(office, factory, hcmOffice);
        PayGroupRule.Facts hanoi = new PayGroupRule.Facts(LE, "EMPLOYEE", "office", UUID.randomUUID());
        PayGroupRule.Facts saigon = new PayGroupRule.Facts(LE, "EMPLOYEE", "OFFICE", hcm);
        assertThat(PayGroupRule.resolve(rules, hanoi, d("2027-02-01"))).contains(office);
        assertThat(PayGroupRule.resolve(rules, saigon, d("2027-02-01"))).contains(hcmOffice);
        assertThat(PayGroupRule.resolve(rules, hanoi, d("2026-12-31"))).isEmpty();
        assertThat(PayGroupRule.resolve(rules, new PayGroupRule.Facts(UUID.randomUUID(), null, "OFFICE", null),
                d("2027-02-01"))).isEqualTo(Optional.empty());
    }

    @Test
    void rulesThatCanMatchTheSameEmploymentWithTheSamePriorityAreAmbiguous() {
        PayGroupRule office = rule(A, null, "OFFICE", null, 100);
        assertThat(office.ambiguousWith(rule(B, null, "FACTORY", null, 100))).isFalse();
        assertThat(office.ambiguousWith(rule(B, null, null, null, 100))).isTrue();          // NULL = any
        assertThat(office.ambiguousWith(rule(B, "EMPLOYEE", "OFFICE", null, 100))).isTrue();
        assertThat(office.ambiguousWith(rule(B, null, "OFFICE", null, 50))).isFalse();
        PayGroupRule later = new PayGroupRule(UUID.randomUUID(), B, LE, null, "OFFICE", null, 100, d("2028-01-01"),
                null, "ACTIVE");
        PayGroupRule ended = new PayGroupRule(UUID.randomUUID(), A, LE, null, "OFFICE", null, 100, d("2027-01-01"),
                d("2028-01-01"), "ACTIVE");
        assertThat(ended.ambiguousWith(later)).isFalse();
        assertThatThrownBy(() -> new PayGroupRule(null, A, LE, null, null, null, 1, d("2027-02-01"),
                d("2027-01-01"), null)).isInstanceOf(ApiException.class);
    }
}

package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.internal.domain.checklist.ChecklistRules;
import vn.yourhrm.people.internal.domain.checklist.ChecklistRules.Candidate;
import vn.yourhrm.people.internal.domain.checklist.ChecklistRules.TaskState;
import vn.yourhrm.people.internal.domain.checklist.TaskDefinition;
import vn.yourhrm.people.internal.domain.offboarding.ObligationRules;
import vn.yourhrm.people.internal.domain.preboarding.PreboardingCatalogue;
import vn.yourhrm.people.internal.domain.preboarding.PreboardingCatalogue.ItemState;

/** Pure rules of checklists (BR-PPL-060/063) and post-separation obligations (BR-PPL-076). */
class LifecycleRulesTest {

    @Test
    void taskDefinitionsAreNormalisedAndValidated() {
        var ok = TaskDefinition.parse(List.of(Map.of("title", " Thu hồi laptop ", "ownerRole", "it",
                "dueOffsetDays", -2, "category", "clearance")));
        assertThat(ok.valid()).isTrue();
        TaskDefinition t = ok.tasks().getFirst();
        assertThat(t.title()).isEqualTo("Thu hồi laptop");
        assertThat(t.ownerRole()).isEqualTo("IT");
        assertThat(t.mandatory()).isTrue();
        assertThat(t.clearance()).isTrue();

        var bad = TaskDefinition.parse(List.of(Map.of("title", "", "ownerRole", "bad role", "dueOffsetDays", 400,
                "category", "X")));
        assertThat(bad.valid()).isFalse();
        assertThat(bad.problems()).extracting(TaskDefinition.Problem::field)
                .containsExactly("title", "ownerRole", "dueOffsetDays", "category");
        assertThat(TaskDefinition.parse(List.of()).valid()).isFalse();
    }

    @Test
    void theMostSpecificTemplateWins() {
        UUID le = UUID.randomUUID();
        Candidate generic = new Candidate(UUID.randomUUID(), null, null);
        Candidate forLe = new Candidate(UUID.randomUUID(), le, null);
        Candidate forCategory = new Candidate(UUID.randomUUID(), null, "STAFF");
        Candidate both = new Candidate(UUID.randomUUID(), le, "STAFF");
        Candidate otherLe = new Candidate(UUID.randomUUID(), UUID.randomUUID(), "STAFF");
        List<Candidate> all = List.of(generic, forLe, forCategory, both, otherLe);
        assertThat(ChecklistRules.pick(all, le, "STAFF")).contains(both);
        assertThat(ChecklistRules.pick(all, le, "MANAGER")).contains(forLe);
        assertThat(ChecklistRules.pick(all, UUID.randomUUID(), "STAFF")).contains(forCategory);
        assertThat(ChecklistRules.pick(List.of(otherLe), le, "STAFF")).isEmpty();
    }

    @Test
    void aChecklistIsCompleteWhenNoMandatoryTaskIsOpen() {
        LocalDate today = LocalDate.of(2026, 3, 10);
        List<TaskState> tasks = List.of(new TaskState("DONE", true, today, "CLEARANCE"),
                new TaskState("OPEN", false, today.minusDays(1), null),
                new TaskState("WAIVED", true, null, "CLEARANCE"));
        assertThat(ChecklistRules.complete(tasks)).isTrue();
        assertThat(ChecklistRules.complete(List.of(new TaskState("OPEN", true, null, null)))).isFalse();
        assertThat(ChecklistRules.complete(List.of(new TaskState("CANCELLED", true, null, null)))).isFalse();
        var p = ChecklistRules.progress(tasks, today);
        assertThat(p.total()).isEqualTo(3);
        assertThat(p.done()).isEqualTo(2);
        assertThat(p.overdue()).isEqualTo(1);
        assertThat(p.clearanceTotal()).isEqualTo(2);
        assertThat(p.clearanceOpen()).isZero();
        assertThat(p.percent()).isEqualTo(67);
        assertThat(ChecklistRules.due(today, -3)).isEqualTo(LocalDate.of(2026, 3, 7));
    }

    @Test
    void obligationDueDatesFollowTheLegalParameter() {
        var rules = ObligationRules.parse(Map.of("si_book_return", Map.of("days", 14, "basis", "WORKING"),
                "WORK_CONFIRMATION", Map.of("days", "7"), "BROKEN", "x"));
        assertThat(rules).containsOnlyKeys("SI_BOOK_RETURN", "WORK_CONFIRMATION");
        LocalDate monday = LocalDate.of(2026, 2, 2);
        assertThat(ObligationRules.due(monday, rules.get("WORK_CONFIRMATION"), (d, n) -> null))
                .isEqualTo(LocalDate.of(2026, 2, 9));
        assertThat(ObligationRules.due(monday, rules.get("SI_BOOK_RETURN"), (d, n) -> d.plusDays(100)))
                .isEqualTo(monday.plusDays(100));
        assertThat(ObligationRules.due(monday, null, (d, n) -> d)).isNull();
        assertThat(ObligationRules.anchorOf(ObligationRules.PIT_WITHHOLDING_CERT)).isEqualTo("REQUEST");
        assertThat(ObligationRules.anchorOf(ObligationRules.SI_BOOK_RETURN)).isEqualTo("TERMINATION");
    }

    @Test
    void preboardingValuesAreValidatedAndCompletionNeedsEveryMandatoryItemSettled() {
        var mobile = PreboardingCatalogue.find("MOBILE").orElseThrow();
        assertThat(PreboardingCatalogue.validate(mobile, " 0912 345.678 ")).isEqualTo("0912345678");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> PreboardingCatalogue.validate(mobile, "12ab"))
                .isInstanceOf(IllegalArgumentException.class);
        var si = PreboardingCatalogue.find("SI_NUMBER").orElseThrow();
        assertThat(PreboardingCatalogue.validate(si, "01234 56789")).isEqualTo("0123456789");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> PreboardingCatalogue.validate(si, "123"))
                .isInstanceOf(IllegalArgumentException.class);
        var items = java.util.List.of(new ItemState("MOBILE", true, "SUBMITTED"),
                new ItemState("ID_SCAN", true, "REJECTED"), new ItemState("DEGREE", false, "PENDING"));
        assertThat(PreboardingCatalogue.missingForSubmit(items)).containsExactly("ID_SCAN");
        assertThat(PreboardingCatalogue.complete(items)).isFalse();
        assertThat(PreboardingCatalogue.complete(java.util.List.of(new ItemState("MOBILE", true, "VERIFIED"),
                new ItemState("ID_SCAN", true, "WAIVED"), new ItemState("DEGREE", false, "PENDING")))).isTrue();
        assertThat(PreboardingCatalogue.editable("VERIFIED")).isFalse();
        assertThat(PreboardingCatalogue.ITEMS).hasSize(11);
    }

    @Test
    void disciplineRulesFollowTheLegalParameter() {
        var p = vn.yourhrm.people.internal.domain.discipline.DisciplineRules.parse(Map.of(
                "months", Map.of("GENERAL", 6, "FINANCE_ASSET_SECRET", 12), "extension_days", 60,
                "max_extend_raise_months", 6,
                "expunge_months", Map.of("REPRIMAND", 3, "EXTEND_RAISE", 6, "DEMOTION", 36),
                "max_days", Map.of("STANDARD", 15, "SPECIAL", 90), "advance_pct", 50));
        var r = vn.yourhrm.people.internal.domain.discipline.DisciplineRules.class;
        LocalDate v = LocalDate.of(2026, 1, 15);
        assertThat(vn.yourhrm.people.internal.domain.discipline.DisciplineRules
                .limitationDeadline(p, "FINANCE_ASSET_SECRET", v)).isEqualTo(LocalDate.of(2027, 1, 15));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> vn.yourhrm.people.internal.domain.discipline
                .DisciplineRules.sanction("fine")).hasMessage("fine-prohibited");
        assertThat(vn.yourhrm.people.internal.domain.discipline.DisciplineRules
                .expungeDate(p, "DISMISSAL", v)).isEmpty();
        assertThat(vn.yourhrm.people.internal.domain.discipline.DisciplineRules
                .earlyExpungeAllowed("EXTEND_RAISE", v, v.plusMonths(6), v.plusDays(91))).isTrue();
        assertThat(vn.yourhrm.people.internal.domain.discipline.DisciplineRules
                .earlyExpungeAllowed("REPRIMAND", v, v.plusMonths(3), v.plusMonths(3))).isFalse();
        assertThat(vn.yourhrm.people.internal.domain.discipline.DisciplineRules.maxSuspensionDays(p, true))
                .isEqualTo(90);
        assertThat(r).isNotNull();
    }
}

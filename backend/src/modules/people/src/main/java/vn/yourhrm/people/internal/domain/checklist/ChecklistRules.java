package vn.yourhrm.people.internal.domain.checklist;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Pure rules of checklists (BR-PPL-060/062/063).
 * <ul>
 *   <li>Template choice: among the ACTIVE templates of the event, those whose legal entity and employee category
 *       are empty or equal to the employee's; the most specific wins (legal entity and category, then legal entity,
 *       then category, then the generic one);</li>
 *   <li>a task is due on anchor + offset;</li>
 *   <li>a checklist is complete when no mandatory task is OPEN (DONE or WAIVED), and at least one task exists;</li>
 *   <li>a task is overdue when OPEN and its due date is before today.</li>
 * </ul>
 */
public final class ChecklistRules {

    public static final Set<String> EVENT_TYPES = Set.of("ONBOARDING", "OFFBOARDING", "TRANSFER");

    private ChecklistRules() {
    }

    /** A template candidate. */
    public record Candidate(UUID id, UUID legalEntityId, String employeeCategoryCode) {
    }

    /** A task's state for the completion and progress rules. */
    public record TaskState(String status, boolean mandatory, LocalDate dueDate, String category) {
    }

    /** Progress counts of a checklist. */
    public record Progress(int total, int done, int open, int overdue, int mandatoryOpen, int clearanceTotal,
            int clearanceOpen) {

        public int percent() {
            return total == 0 ? 0 : (int) Math.round(100.0 * done / total);
        }
    }

    public static Optional<Candidate> pick(List<Candidate> candidates, UUID legalEntityId, String employeeCategory) {
        return candidates.stream()
                .filter(c -> c.legalEntityId() == null || c.legalEntityId().equals(legalEntityId))
                .filter(c -> c.employeeCategoryCode() == null
                        || c.employeeCategoryCode().equals(employeeCategory))
                .max(Comparator.comparingInt(ChecklistRules::specificity));
    }

    private static int specificity(Candidate c) {
        return (c.legalEntityId() != null ? 2 : 0) + (c.employeeCategoryCode() != null ? 1 : 0);
    }

    public static LocalDate due(LocalDate anchor, int offsetDays) {
        return anchor == null ? null : anchor.plusDays(offsetDays);
    }

    public static boolean complete(List<TaskState> tasks) {
        List<TaskState> live = tasks.stream().filter(t -> !"CANCELLED".equals(t.status())).toList();
        return !live.isEmpty() && live.stream().noneMatch(t -> t.mandatory() && "OPEN".equals(t.status()));
    }

    public static boolean overdue(TaskState t, LocalDate today) {
        return "OPEN".equals(t.status()) && t.dueDate() != null && t.dueDate().isBefore(today);
    }

    public static Progress progress(List<TaskState> tasks, LocalDate today) {
        List<TaskState> live = tasks.stream().filter(t -> !"CANCELLED".equals(t.status())).toList();
        int done = (int) live.stream().filter(t -> List.of("DONE", "WAIVED").contains(t.status())).count();
        int open = (int) live.stream().filter(t -> "OPEN".equals(t.status())).count();
        int overdue = (int) live.stream().filter(t -> overdue(t, today)).count();
        int mandatoryOpen = (int) live.stream().filter(t -> t.mandatory() && "OPEN".equals(t.status())).count();
        int clearance = (int) live.stream().filter(t -> Objects.equals("CLEARANCE", t.category())).count();
        int clearanceOpen = (int) live.stream()
                .filter(t -> Objects.equals("CLEARANCE", t.category()) && "OPEN".equals(t.status())).count();
        return new Progress(live.size(), done, open, overdue, mandatoryOpen, clearance, clearanceOpen);
    }
}

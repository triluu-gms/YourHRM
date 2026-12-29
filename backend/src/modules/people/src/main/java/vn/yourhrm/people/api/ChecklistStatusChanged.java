package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.ChecklistStatusChanged} (BR-PPL-060/062/063, Dev3 ppl-p2): an on/offboarding or transfer checklist was
 * opened, completed (every mandatory task done or waived) or cancelled. Consumers: Core's access plan may wait for
 * the ACCESS clearance of an offboarding; reporting. No task contents, no personal data (D7).
 *
 * @param eventKind         ONBOARDING | OFFBOARDING | TRANSFER
 * @param status            OPENED | COMPLETED | CANCELLED
 * @param sourceRefId       the separation (OFFBOARDING) or assignment key (TRANSFER); null for the hire
 * @param clearanceComplete every CLEARANCE task (IT, Finance, Admin sign-off) is done or waived
 */
public record ChecklistStatusChanged(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID checklistId, String eventKind, String status, UUID sourceRefId, int totalTasks,
        int doneTasks, boolean clearanceComplete) implements PeopleEvent {

    public static final String OPENED = "OPENED";
    public static final String COMPLETED = "COMPLETED";
    public static final String CANCELLED = "CANCELLED";

    @Override
    public String eventType() {
        return "people.ChecklistStatusChanged";
    }
}

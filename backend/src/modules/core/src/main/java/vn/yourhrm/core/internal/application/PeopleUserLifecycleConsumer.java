package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.internal.application.UserProvisioningService.Hire;
import vn.yourhrm.core.internal.application.UserProvisioningService.Termination;
import vn.yourhrm.core.internal.infra.CoreInbox;
import vn.yourhrm.core.internal.infra.CoreInbox.Outcome;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Bus consumer {@code core.UserLifecycle} (P-04, C-07 / C-08, US-CORE-031/032): People's employment and separation
 * events from {@code hr.outbox_event} drive the tenant user accounts ({@link UserProvisioningService}). The payload is
 * parsed here into Core's own records (Core may not depend on People). Deduped through {@code core.inbox_message}; a
 * failure is thrown so the bus retries it and finally parks it DEAD for operations.
 */
@Component
class PeopleUserLifecycleConsumer implements BusConsumer {

    static final String NAME = "core.UserLifecycle";
    static final String HIRED = "people.EmployeeHired";
    static final String HIRE_CANCELLED = "people.HireCancelled";
    static final String TERMINATION_SCHEDULED = "people.TerminationScheduled";
    static final String TERMINATION_CANCELLED = "people.TerminationCancelled";
    static final String TERMINATED = "people.EmployeeTerminated";

    private final CoreInbox inbox;
    private final UserProvisioningService provisioning;
    private final JsonMapper json;

    PeopleUserLifecycleConsumer(CoreInbox inbox, UserProvisioningService provisioning, JsonMapper json) {
        this.inbox = inbox;
        this.provisioning = provisioning;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(HIRED, HIRE_CANCELLED, TERMINATION_SCHEDULED, TERMINATION_CANCELLED, TERMINATED);
    }

    @Override
    @Transactional
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        UUID id = event.eventId();
        Outcome outcome = inbox.handle(NAME, id, event.eventType(), () -> switch (event.eventType()) {
            case HIRED -> provisioning.onHired(new Hire(id, uuid(p, "legalEntityId"), uuid(p, "personId"),
                    uuid(p, "employmentId"), p.path("preview").asBoolean(false), text(p, "hireType"),
                    text(p, "employeeNo"), text(p, "fullName"), date(p, "hireDate", date(p, "effectiveDate", null)),
                    uuid(p, "previousEmploymentId")));
            case HIRE_CANCELLED -> provisioning.onHireCancelled(id, uuid(p, "employmentId"));
            case TERMINATION_SCHEDULED -> provisioning.onTerminationScheduled(new Termination(id,
                    uuid(p, "employmentId"), date(p, "terminationDate", date(p, "effectiveDate", null)),
                    date(p, "lastWorkingDate", null), date(p, "accessRevocationDate", null),
                    instant(p, "accessRevocationAt")));
            case TERMINATION_CANCELLED -> provisioning.onTerminationCancelled(id, uuid(p, "employmentId"));
            case TERMINATED -> provisioning.onEmployeeTerminated(id, uuid(p, "employmentId"),
                    date(p, "accessRevocationDate", null), date(p, "terminationDate", date(p, "effectiveDate", null)));
            default -> false;
        });
        if (outcome == Outcome.FAILED) {
            throw new IllegalStateException("Core could not apply " + event.eventType() + " " + id);
        }
    }

    private static UUID uuid(JsonNode p, String field) {
        JsonNode n = p.get(field);
        return n == null || n.isNull() || n.asString().isBlank() ? null : UUID.fromString(n.asString());
    }

    private static String text(JsonNode p, String field) {
        JsonNode n = p.get(field);
        return n == null || n.isNull() ? null : n.asString();
    }

    private static LocalDate date(JsonNode p, String field, LocalDate fallback) {
        JsonNode n = p.get(field);
        return n == null || n.isNull() || n.asString().isBlank() ? fallback : LocalDate.parse(n.asString());
    }

    private static Instant instant(JsonNode p, String field) {
        JsonNode n = p.get(field);
        if (n == null || n.isNull()) {
            return null;
        }
        // Jackson writes an Instant either as ISO text or as epoch seconds with nanos
        return n.isNumber() ? Instant.ofEpochMilli(Math.round(n.asDouble() * 1000)) : Instant.parse(n.asString());
    }
}

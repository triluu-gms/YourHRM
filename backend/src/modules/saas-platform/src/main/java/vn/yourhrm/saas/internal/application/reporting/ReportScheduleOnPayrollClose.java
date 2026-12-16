package vn.yourhrm.saas.internal.application.reporting;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.SaasInbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Scheduled reports on payroll close (BR-SAAS-048, D-dev2-16; CO {@code pay.PayrollRunStatusChanged}): when a REGULAR
 * run of a legal entity reaches a closing status ({@code yhrm.saas.reporting.payroll-close-statuses}, APPROVED until
 * BA decides between APPROVED and PAID / CLOSED), every active ON_PAYROLL_CLOSE schedule of that legal entity queues
 * its export as its owner ({@link ReportScheduleService#runOnPayrollClose}). Deduped through {@code saas.inbox_message}
 * in the same transaction as the queued exports; the event is parsed as JSON, never as Payroll's class (no change to
 * Payroll).
 */
@Component
class ReportScheduleOnPayrollClose implements BusConsumer {

    static final String NAME = "saas.ReportScheduleOnPayrollClose";
    static final String EVENT = "pay.PayrollRunStatusChanged";

    private final SaasInbox inbox;
    private final ReportScheduleService schedules;
    private final JsonMapper json;
    private final Set<String> closing;

    ReportScheduleOnPayrollClose(SaasInbox inbox, ReportScheduleService schedules, JsonMapper json,
            @Value("${yhrm.saas.reporting.payroll-close-statuses:APPROVED}") List<String> closing) {
        this.inbox = inbox;
        this.schedules = schedules;
        this.json = json;
        this.closing = Set.copyOf(closing);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(EVENT);
    }

    @Override
    @SaasTransactional
    public void handle(BusEvent event) {
        inbox.handle(NAME, event.eventId(), event.eventType(), () -> apply(event));
    }

    private boolean apply(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        if (!"REGULAR".equals(p.path("runType").asString("")) || !closing.contains(p.path("status").asString(""))
                || p.path("legalEntityId").isMissingNode() || p.path("legalEntityId").isNull()) {
            return false;
        }
        UUID runId = p.path("runId").isMissingNode() ? null : UUID.fromString(p.path("runId").asString());
        return schedules.runOnPayrollClose(UUID.fromString(p.path("legalEntityId").asString()), runId) > 0;
    }
}

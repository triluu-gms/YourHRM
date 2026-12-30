package vn.yourhrm.recruitment.internal.interview;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Development adapter of {@link CalendarConnector} (no external call): nobody is busy outside Recruitment, events get
 * a local reference and video interviews a placeholder link under {@code https://meet.invalid/}, which cannot resolve.
 * Replaced by the SaaS calendar connector once it exists (GAP-052).
 */
@Component
class StubCalendarConnector implements CalendarConnector {

    @Override
    public String code() {
        return "STUB";
    }

    @Override
    public Map<UUID, List<Busy>> freeBusy(Collection<UUID> userAccountIds, Instant from, Instant to) {
        return Map.of();
    }

    @Override
    public CreatedEvent createEvent(UUID interviewId, Instant start, Instant end, Collection<UUID> panelUserIds,
            boolean video) {
        return new CreatedEvent(Map.of("stub", "rec-interview-" + interviewId),
                video ? "https://meet.invalid/rec/" + interviewId : null);
    }

    @Override
    public void cancelEvent(UUID interviewId, Map<String, String> eventRefs) {
        // nothing to cancel outside Recruitment
    }
}

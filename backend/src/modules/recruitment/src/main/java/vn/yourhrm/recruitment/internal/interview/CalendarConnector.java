package vn.yourhrm.recruitment.internal.interview;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Port to the tenant's calendar and video-meeting connector (Google Workspace / Microsoft 365 / Zoom, BRD C23,
 * BR-REC-033/034 "S"). The SaaS connector framework does not provide one yet (GAP-052), so the only adapter is
 * {@link StubCalendarConnector}: no external call, no busy time, placeholder meeting links. Recruitment's own scheduled
 * interviews are always taken into account for free/busy, connector or not.
 */
public interface CalendarConnector {

    /** A busy interval [start, end). */
    record Busy(Instant start, Instant end) {
    }

    /**
     * @param eventRefs  connector event ids by provider, stored in {@code rec.interview.calendar_event_refs}
     * @param meetingUrl a video link created with the event, or null
     */
    record CreatedEvent(Map<String, String> eventRefs, String meetingUrl) {
    }

    /** Connector code shown to users, e.g. STUB, GOOGLE, M365. */
    String code();

    /** External busy time of the users in [from, to). */
    Map<UUID, List<Busy>> freeBusy(Collection<UUID> userAccountIds, Instant from, Instant to);

    /** Creates (or replaces) the calendar event of an interview for its panel; {@code video} asks for a meeting link. */
    CreatedEvent createEvent(UUID interviewId, Instant start, Instant end, Collection<UUID> panelUserIds,
            boolean video);

    /** Cancels the event of an interview (no-op when it has none). */
    void cancelEvent(UUID interviewId, Map<String, String> eventRefs);
}

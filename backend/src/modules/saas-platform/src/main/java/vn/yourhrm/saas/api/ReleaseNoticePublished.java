package vn.yourhrm.saas.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * An operator published a release note or maintenance notice (US-SAAS-073). Global (sentinel tenant); SaaS's own
 * consumer notifies every live tenant's users who may see notices. Titles only, no body.
 *
 * @param kind RELEASE_NOTE or MAINTENANCE
 */
public record ReleaseNoticePublished(UUID noticeId, String kind, String titleVi, String titleEn, Instant startsAt,
        Instant endsAt) implements SaasEvent {

    public static final String TYPE = "saas.ReleaseNoticePublished";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public UUID tenantId() {
        return null;
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public String aggregateType() {
        return "release_notice";
    }

    @Override
    public UUID aggregateId() {
        return noticeId;
    }

    @Override
    public LocalDate effectiveDate() {
        return null;
    }
}

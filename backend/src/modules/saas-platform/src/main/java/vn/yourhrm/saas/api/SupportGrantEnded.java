package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A platform support grant ended (US-SAAS-016, BR-SAAS-037): expired, revoked by the tenant, ended by the operator,
 * or withdrawn before it was decided. Carries the session summary as counts only; Core sends it to the tenant users
 * who oversee operator access. The detail stays in the operator access log.
 *
 * @param operatorName operator shown to the tenant (vendor staff, P1)
 * @param endReason    EXPIRED | REVOKED_BY_TENANT | ENDED_BY_OPERATOR | WITHDRAWN
 * @param requests     accepted requests under the grant
 * @param changes      write requests
 * @param exports      export requests
 */
public record SupportGrantEnded(UUID tenantId, UUID supportGrantId, String ticketRef, String operatorName,
        String endReason, long requests, long changes, long exports, LocalDate effectiveDate) implements SaasEvent {

    public static final String TYPE = "saas.SupportGrantEnded";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public String aggregateType() {
        return "support_grant";
    }

    @Override
    public UUID aggregateId() {
        return supportGrantId;
    }
}

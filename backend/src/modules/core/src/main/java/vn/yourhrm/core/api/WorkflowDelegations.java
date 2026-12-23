package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Approval delegation (BR-CORE-055) for other modules acting for the current user (e.g. People's MSS page,
 * BR-PPL-122): the user's own delegations, a new one and its revocation. Every call acts for the user of the
 * {@code TenantContext} (no user: 401-style failure); the calling module checks its own permission first. Same rules as
 * Core's {@code /api/v1/core/workflow/delegations}: not to oneself, not in the past, {@code validTo} exclusive, no
 * overlap with another active delegation of the same process types.
 */
public interface WorkflowDelegations {

    /**
     * @param processTypeCodes empty = every process type
     * @param status           ACTIVE, REVOKED or EXPIRED (Core); {@code current} = in force today
     */
    record Delegation(UUID id, UUID delegatorUserId, UUID delegateUserId, List<String> processTypeCodes,
            boolean includePending, LocalDate validFrom, LocalDate validTo, String reason, String source,
            String status, boolean current) {
    }

    record Create(UUID delegateUserId, List<String> processTypeCodes, boolean includePending, LocalDate validFrom,
            LocalDate validTo, String reason) {
    }

    /** Delegations the current user gave (newest first). */
    List<Delegation> mine();

    Delegation createMine(Create command);

    /** Revokes one of the current user's own delegations (404 for another user's). */
    Delegation revokeMine(UUID delegationId);
}

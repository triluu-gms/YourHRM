package vn.yourhrm.saas.internal.domain.legal;

import java.time.Instant;
import java.util.UUID;

/**
 * A versioned set of a tenant's overrides ({@code saas.legal_param_override_set}, US-SAAS-034). Each set is a full
 * snapshot: only the tenant's one ACTIVE set is consulted. Lifecycle DRAFT → PENDING_APPROVAL → ACTIVE (the previous
 * ACTIVE set becomes SUPERSEDED) or REJECTED; a withdrawn or cancelled approval returns the set to DRAFT. The lines
 * of a set never change after it was created.
 */
public record OverrideSet(UUID id, int version, String status, UUID checkedAgainstPackId, UUID workflowInstanceId,
        Instant activatedAt, Instant createdAt, UUID createdBy) {

    public static final String DRAFT = "DRAFT";
    public static final String PENDING_APPROVAL = "PENDING_APPROVAL";
    public static final String ACTIVE = "ACTIVE";
    public static final String SUPERSEDED = "SUPERSEDED";
    public static final String REJECTED = "REJECTED";
}

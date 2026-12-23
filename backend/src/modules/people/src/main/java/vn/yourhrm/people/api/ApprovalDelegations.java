package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Dev1 ppl-p2, BR-PPL-122: the current user's delegations of their approvals (Core workflow delegation, BR-CORE-055)
 * as the MSS page needs them. All calls act for the user of the {@code TenantContext}.
 *
 * <p>PPL-INTEGRATE: implemented by an adapter over Core's {@code DelegationService} ({@code mine}, {@code create}
 * with {@code CreateCommand(delegateUserId, processTypeCodes, includePending, validFrom, validTo, reason)},
 * {@code revoke}) once {@code dev2/core-p2-workflow} is merged and exposes it in {@code core.api}. Until then
 * {@link #NONE} (delegation unavailable) is used and the tests register a fake.
 */
public interface ApprovalDelegations {

    /**
     * @param processTypeCodes empty = every process type
     * @param validTo          exclusive
     * @param status           ACTIVE | SCHEDULED | EXPIRED | REVOKED
     */
    record Delegation(UUID id, UUID delegatorUserId, UUID delegateUserId, Set<String> processTypeCodes,
            boolean includePending, LocalDate validFrom, LocalDate validTo, String reason, String status) {
    }

    record Create(UUID delegateUserId, Set<String> processTypeCodes, boolean includePending, LocalDate validFrom,
            LocalDate validTo, String reason) {
    }

    boolean available();

    List<Delegation> mine();

    Delegation create(Create command);

    /** Revokes one of the current user's delegations. */
    void revoke(UUID delegationId);

    ApprovalDelegations NONE = new ApprovalDelegations() {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public List<Delegation> mine() {
            return List.of();
        }

        @Override
        public Delegation create(Create command) {
            throw new UnsupportedOperationException("Approval delegation is not available");
        }

        @Override
        public void revoke(UUID delegationId) {
            throw new UnsupportedOperationException("Approval delegation is not available");
        }
    };
}

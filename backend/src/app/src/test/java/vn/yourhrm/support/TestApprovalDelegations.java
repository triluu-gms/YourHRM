package vn.yourhrm.support;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.people.api.ApprovalDelegations;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Dev1 ppl-p2: fake of Core's workflow delegations for People's MSS (BR-PPL-122) until Core's
 * {@code DelegationService} is integrated (PPL-INTEGRATE). Keeps the delegations in memory per delegator.
 */
public class TestApprovalDelegations implements ApprovalDelegations {

    private static final Map<UUID, Delegation> ALL = new ConcurrentHashMap<>();

    private static UUID me() {
        return TenantContext.current().userAccountId();
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public List<Delegation> mine() {
        return ALL.values().stream().filter(d -> d.delegatorUserId().equals(me())).toList();
    }

    @Override
    public Delegation create(Create c) {
        Delegation d = new Delegation(UUID.randomUUID(), me(), c.delegateUserId(), c.processTypeCodes(),
                c.includePending(), c.validFrom(), c.validTo(), c.reason(), "SCHEDULED");
        ALL.put(d.id(), d);
        return d;
    }

    @Override
    public void revoke(UUID id) {
        ALL.computeIfPresent(id, (k, d) -> new Delegation(d.id(), d.delegatorUserId(), d.delegateUserId(),
                d.processTypeCodes(), d.includePending(), d.validFrom(), d.validTo(), d.reason(), "REVOKED"));
    }
}

package vn.yourhrm.core.internal.application;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.WorkflowDelegations;
import vn.yourhrm.core.internal.application.DelegationService.CreateCommand;
import vn.yourhrm.core.internal.application.DelegationService.DelegationView;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** {@link WorkflowDelegations} over {@link DelegationService} (BR-CORE-055), for People's MSS (BR-PPL-122). */
@Service
class WorkflowDelegationsService implements WorkflowDelegations {

    private final DelegationService delegations;

    WorkflowDelegationsService(DelegationService delegations) {
        this.delegations = delegations;
    }

    @Override
    public List<Delegation> mine() {
        UUID me = TenantContext.current().userAccountId();
        return delegations.mine().stream().filter(d -> d.delegatorUserId().equals(me))
                .map(WorkflowDelegationsService::view).toList();
    }

    @Override
    public Delegation createMine(Create c) {
        return view(delegations.createMine(new CreateCommand(c.delegateUserId(), c.processTypeCodes(),
                c.includePending(), c.validFrom(), c.validTo(), c.reason())));
    }

    @Override
    public Delegation revokeMine(UUID delegationId) {
        return view(delegations.revoke(delegationId, false));
    }

    private static Delegation view(DelegationView d) {
        return new Delegation(d.id(), d.delegatorUserId(), d.delegateUserId(),
                d.processTypeCodes() == null ? List.of() : d.processTypeCodes(), d.includePending(), d.validFrom(),
                d.validTo(), d.reason(), d.source(), d.status(), d.current());
    }
}

package vn.yourhrm.people.internal.infra.mss;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.WorkflowDelegations;
import vn.yourhrm.people.api.ApprovalDelegations;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * {@link ApprovalDelegations} over Core's workflow delegation ({@link WorkflowDelegations}, BR-CORE-055) for the MSS
 * page (BR-PPL-122). Core's ACTIVE delegation that has not started yet is shown as SCHEDULED, one whose end has passed
 * as EXPIRED (Core's housekeeping sets EXPIRED later).
 */
@Component
class CoreApprovalDelegations implements ApprovalDelegations {

    private final WorkflowDelegations core;
    private final BusinessClock clock;

    CoreApprovalDelegations(WorkflowDelegations core, BusinessClock clock) {
        this.core = core;
        this.clock = clock;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public List<Delegation> mine() {
        return core.mine().stream().map(this::view).toList();
    }

    @Override
    public Delegation create(Create c) {
        return view(core.createMine(new WorkflowDelegations.Create(c.delegateUserId(),
                c.processTypeCodes() == null ? List.of() : c.processTypeCodes().stream().sorted().toList(),
                c.includePending(), c.validFrom(), c.validTo(), c.reason())));
    }

    @Override
    public void revoke(UUID delegationId) {
        core.revokeMine(delegationId);
    }

    private Delegation view(WorkflowDelegations.Delegation d) {
        String status = d.status();
        if ("ACTIVE".equals(status) && !d.current()) {
            status = d.validFrom().isAfter(clock.today()) ? "SCHEDULED" : "EXPIRED";
        }
        return new Delegation(d.id(), d.delegatorUserId(), d.delegateUserId(),
                new LinkedHashSet<>(d.processTypeCodes()), d.includePending(), d.validFrom(), d.validTo(), d.reason(),
                status);
    }
}

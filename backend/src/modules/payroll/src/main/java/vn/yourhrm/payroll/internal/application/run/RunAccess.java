package vn.yourhrm.payroll.internal.application.run;

import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The one gate to a payroll run and everything derived from it (results, bank files, GL journal): the permission on
 * the run's legal entity; outside the scope the run looks unknown (404). Runs inside the caller's Payroll transaction.
 */
@Component
public class RunAccess {

    private final RunStore store;
    private final AuthorizationService authz;

    RunAccess(RunStore store, AuthorizationService authz) {
        this.store = store;
        this.authz = authz;
    }

    /** The run if the current user holds {@code permission} on it, else 404 (also when it does not exist). */
    public RunRow visible(UUID runId, String permission, boolean lock) {
        return store.run(runId, lock).filter(r -> can(permission, r))
                .orElseThrow(() -> ApiException.notFound("payroll run", runId));
    }

    /** Whether the current user holds {@code permission} on the run. */
    public boolean can(String permission, RunRow run) {
        return authz.can(permission, new AuthorizationTarget.LegalEntity(run.legalEntityId()));
    }
}

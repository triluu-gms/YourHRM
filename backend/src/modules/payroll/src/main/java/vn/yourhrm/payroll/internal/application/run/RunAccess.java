package vn.yourhrm.payroll.internal.application.run;

import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupAccessStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The one gate to a payroll run and everything derived from it (results, bank files, GL journal): the permission on
 * the run's legal entity and, for a confidential pay group, being one of its named users (US-PAY-109, BR-PAY-120,
 * P16-03); otherwise the run looks unknown (404). Runs inside the caller's Payroll transaction.
 */
@Component
public class RunAccess {

    private final RunStore store;
    private final AuthorizationService authz;
    private final PayGroupAccessStore groupAccess;

    RunAccess(RunStore store, AuthorizationService authz, PayGroupAccessStore groupAccess) {
        this.store = store;
        this.authz = authz;
        this.groupAccess = groupAccess;
    }

    /** The run if the current user holds {@code permission} on it, else 404 (also when it does not exist). */
    public RunRow visible(UUID runId, String permission, boolean lock) {
        return store.run(runId, lock).filter(r -> can(permission, r))
                .orElseThrow(() -> ApiException.notFound("payroll run", runId));
    }

    /** Whether the current user holds {@code permission} on the run. */
    public boolean can(String permission, RunRow run) {
        return can(permission, run.legalEntityId(), run.payGroupId());
    }

    /**
     * Whether the current user holds {@code permission} on the legal entity and may see the pay group's data (not
     * confidential, or a named user).
     */
    public boolean can(String permission, UUID legalEntityId, UUID payGroupId) {
        return authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId)) && groupVisible(payGroupId);
    }

    /** Whether the current user may see the data of the pay group (BR-PAY-120). */
    public boolean groupVisible(UUID payGroupId) {
        return payGroupId == null || groupAccess.visible(payGroupId, TenantContext.current().userAccountId());
    }
}

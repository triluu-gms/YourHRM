package vn.yourhrm.payroll.internal.application.paygroup;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupAccessStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.GroupRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The named users of a confidential pay group (US-PAY-109, BR-PAY-120; decision P16-03). Only they see the group's
 * runs, results, bank files and GL journals, on top of the RBAC scope of the legal entity. The list is kept by a user
 * holding {@code pay.paygroup.confidential} on the group's legal entity (hidden = 404); every addition and removal is
 * row-audited.
 */
@Service
public class PayGroupAccessService {

    public record AccessView(UUID payGroupId, UUID userAccountId, String note, Instant grantedAt, UUID grantedBy) {
    }

    public record AccessList(UUID payGroupId, boolean confidential, List<AccessView> users) {
    }

    private final PayGroupStore groups;
    private final PayGroupAccessStore store;
    private final AuthorizationService authz;

    PayGroupAccessService(PayGroupStore groups, PayGroupAccessStore store, AuthorizationService authz) {
        this.groups = groups;
        this.store = store;
        this.authz = authz;
    }

    @PayTransactional(readOnly = true)
    public AccessList list(UUID payGroupId) {
        GroupRow g = group(payGroupId);
        return new AccessList(g.id(), g.spec().confidential(), store.list(g.id()).stream()
                .map(a -> new AccessView(a.payGroupId(), a.userAccountId(), a.note(), a.createdAt(), a.createdBy()))
                .toList());
    }

    @PayTransactional
    public AccessList add(UUID payGroupId, UUID userAccountId, String note) {
        GroupRow g = group(payGroupId);
        if (userAccountId == null) {
            throw ApiException.unprocessable("user-required", "The user account is required");
        }
        store.add(g.id(), userAccountId, note == null || note.isBlank() ? null : note.strip());
        return list(payGroupId);
    }

    @PayTransactional
    public void remove(UUID payGroupId, UUID userAccountId) {
        GroupRow g = group(payGroupId);
        if (!store.remove(g.id(), userAccountId)) {
            throw ApiException.notFound("named user of the pay group", userAccountId);
        }
    }

    /** The group, if the user may keep its list; 404 outside the legal entity scope, 403 without the permission. */
    private GroupRow group(UUID id) {
        GroupRow g = groups.group(id).orElseThrow(() -> ApiException.notFound("pay group", id));
        AuthorizationTarget le = new AuthorizationTarget.LegalEntity(g.spec().legalEntityId());
        if (!authz.can(PayrollPermissions.PAYGROUP_CONFIDENTIAL, le)) {
            if (authz.can(PayrollPermissions.PAYGROUP_VIEW, le)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Missing "
                        + PayrollPermissions.PAYGROUP_CONFIDENTIAL);
            }
            throw ApiException.notFound("pay group", id);
        }
        return g;
    }
}

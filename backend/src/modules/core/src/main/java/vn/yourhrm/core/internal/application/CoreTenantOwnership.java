package vn.yourhrm.core.internal.application;

import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.application.RoleAssignmentService.GrantCommand;
import vn.yourhrm.core.internal.domain.SystemRoleCodes;
import vn.yourhrm.saas.api.TenantOwnership;
import vn.yourhrm.shared.auth.api.ScopeType;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/** Core side of the tenant ownership transfer (BR-SAAS-020): the TENANT_OWNER role follows the new owner. */
@Service
class CoreTenantOwnership implements TenantOwnership {

    private final RoleAssignmentService assignments;
    private final JdbcClient jdbc;
    private final BusinessClock clock;

    CoreTenantOwnership(RoleAssignmentService assignments, JdbcClient jdbc, BusinessClock clock) {
        this.assignments = assignments;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void moveOwnerRole(UUID fromUserAccountId, UUID toUserAccountId) {
        UUID t = TenantContext.current().tenantId();
        UUID role = jdbc.sql("select id from core.role where tenant_id = :t and code = :c and is_system")
                .param("t", t).param("c", SystemRoleCodes.TENANT_OWNER).query(UUID.class).optional()
                .orElseThrow(() -> new IllegalStateException("The TENANT_OWNER system role is not seeded"));
        if (active(t, toUserAccountId, role).isEmpty()) {
            assignments.grant(toUserAccountId, new GrantCommand(role, ScopeType.TENANT, Set.of(), true, null, null));
        }
        if (fromUserAccountId != null && !fromUserAccountId.equals(toUserAccountId)) {
            for (UUID a : active(t, fromUserAccountId, role)) {
                assignments.revoke(fromUserAccountId, a);
            }
        }
    }

    private java.util.List<UUID> active(UUID t, UUID user, UUID role) {
        return jdbc.sql("""
                        select id from core.role_assignment
                         where tenant_id = :t and user_id = :u and role_id = :r
                           and valid_from <= :d and (valid_to is null or valid_to > :d)""")
                .param("d", clock.today()).param("t", t).param("u", user).param("r", role).query(UUID.class).list();
    }
}

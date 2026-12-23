package vn.yourhrm.core.internal.application;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * BR-CORE-036: a role is privileged when it holds a permission flagged {@code is_privileged} in the global catalogue;
 * granting it needs an approved grant request while the tenant setting {@code core.role_grant_approval_required} is
 * on (default on). Runs in the caller's transaction.
 */
@Component
public class RoleGrantPolicy {

    private final JdbcClient jdbc;
    private final Settings settings;
    private final BusinessClock clock;

    public RoleGrantPolicy(JdbcClient jdbc, Settings settings, BusinessClock clock) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.clock = clock;
    }

    /** Privileged permissions the role holds (empty = not privileged). */
    public List<String> privilegedPermissions(UUID roleId) {
        return jdbc.sql("""
                        select rp.permission_code from core.role_permission rp
                          join core.permission p on p.permission_code = rp.permission_code
                         where rp.tenant_id = :t and rp.role_id = :r and p.is_privileged
                         order by 1""")
                .param("t", TenantContext.current().tenantId()).param("r", roleId).query(String.class).list();
    }

    public boolean approvalEnabled() {
        return settings.booleanValue(AccessConfigCatalogues.SETTING_APPROVAL_REQUIRED, Settings.Scope.tenant(),
                clock.today());
    }

    public boolean requiresApproval(UUID roleId) {
        return !privilegedPermissions(roleId).isEmpty() && approvalEnabled();
    }
}

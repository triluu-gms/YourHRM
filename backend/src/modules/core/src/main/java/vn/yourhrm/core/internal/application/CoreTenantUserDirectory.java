package vn.yourhrm.core.internal.application;

import java.sql.Date;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.domain.SystemRoleCodes;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Core's side of the identity directory SPI (ADR-0005: Core owns {@code user_account} and roles, SaaS drives
 * Keycloak). Read under RLS in a read-only Core transaction of the caller's tenant context.
 *
 * <p>Privileged roles (MFA mandatory, BR-SAAS-039 / US-SAAS-024): the system roles TENANT_OWNER and HR_ADMIN, and every
 * role that carries a permission that is privileged (BR-CORE-036), needs step-up, is a sensitive view
 * ({@code VIEW_SENSITIVE}), an {@code ADMIN} action or a payroll approval ({@code pay.*} APPROVE).
 */
@Component
public class CoreTenantUserDirectory implements TenantUserDirectory {

    private static final String USER_COLUMNS = """
            select u.id, u.login, u.display_name, u.email, u.status, u.identity_id, u.person_id, u.employment_id,
                   u.locale from core.user_account u""";

    private final JdbcClient jdbc;
    private final UserService users;
    private final BusinessClock clock;

    public CoreTenantUserDirectory(JdbcClient jdbc, UserService users, BusinessClock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DirectoryUser> find(UUID tenantId, UUID userAccountId) {
        return findAll(tenantId, List.of(userAccountId)).stream().findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DirectoryUser> findAll(UUID tenantId, Collection<UUID> userAccountIds) {
        if (userAccountIds.isEmpty()) {
            return List.of();
        }
        return load(tenantId, jdbc.sql(USER_COLUMNS + " where u.tenant_id = :t and u.id in (:ids) order by u.login")
                .param("t", tenantId).param("ids", List.copyOf(new LinkedHashSet<>(userAccountIds))));
    }

    @Override
    @Transactional(readOnly = true)
    public List<DirectoryUser> withIdentity(UUID tenantId) {
        return load(tenantId, jdbc.sql(USER_COLUMNS + " where u.tenant_id = :t and u.identity_id is not null order by u.login")
                .param("t", tenantId));
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> mfaRequiredRoleCodes(UUID tenantId) {
        return new LinkedHashSet<>(jdbc.sql("""
                        select r.code from core.role r
                         where r.tenant_id = :t
                           and ((r.is_system and r.code in (:owner, :admin))
                                or exists (select 1 from core.role_permission rp
                                             join core.permission p on p.permission_code = rp.permission_code
                                            where rp.tenant_id = r.tenant_id and rp.role_id = r.id
                                              and (p.is_privileged or p.requires_step_up
                                                   or p.action in ('VIEW_SENSITIVE', 'ADMIN')
                                                   or (p.owner_module = 'pay' and p.action = 'APPROVE'))))
                         order by r.code""")
                .param("t", tenantId).param("owner", SystemRoleCodes.TENANT_OWNER)
                .param("admin", SystemRoleCodes.HR_ADMIN)
                .query(String.class).list());
    }

    @Override
    public void linkIdentity(UUID tenantId, UUID userAccountId, UUID identityId) {
        users.linkIdentity(userAccountId, identityId);
    }

    private List<DirectoryUser> load(UUID tenantId, JdbcClient.StatementSpec spec) {
        record Row(UUID id, String login, String displayName, String email, String status, UUID identityId,
                UUID personId, UUID employmentId, String locale) {
        }
        List<Row> rows = spec.query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                rs.getObject(8, UUID.class), rs.getString(9))).list();
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, Set<String>> roles = new HashMap<>();
        jdbc.sql("""
                        select a.user_id, r.code from core.role_assignment a
                          join core.role r on r.tenant_id = a.tenant_id and r.id = a.role_id
                         where a.tenant_id = :t and a.user_id in (:ids)
                           and a.valid_from <= :d and (a.valid_to is null or a.valid_to > :d)""")
                .param("t", tenantId).param("ids", rows.stream().map(Row::id).toList())
                .param("d", Date.valueOf(clock.today()))
                .query(rs -> {
                    roles.computeIfAbsent(rs.getObject(1, UUID.class), k -> new LinkedHashSet<>()).add(rs.getString(2));
                });
        List<DirectoryUser> out = new ArrayList<>(rows.size());
        for (Row r : rows) {
            out.add(new DirectoryUser(r.id(), r.login(), r.displayName(), r.email(), r.status(), r.identityId(),
                    r.personId(), r.employmentId(), r.locale(), roles.getOrDefault(r.id(), Set.of())));
        }
        return out;
    }
}

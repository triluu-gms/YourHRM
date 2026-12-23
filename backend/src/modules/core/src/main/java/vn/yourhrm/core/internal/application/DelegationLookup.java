package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Which delegation applies to a new task (BR-CORE-055): the delegator's ACTIVE delegation whose period covers the day
 * and whose process types include the request's (none listed = all). Read-only; used by the engine when it creates a
 * task. One level only: the engine never looks up the delegate's own delegation.
 */
@Component
public class DelegationLookup {

    private final JdbcClient jdbc;

    public DelegationLookup(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Delegation(UUID id, UUID delegator, UUID delegate) {
    }

    public Optional<Delegation> activeFor(UUID delegator, String processTypeCode, LocalDate date) {
        return jdbc.sql("""
                        select id, delegator_user_id, delegate_user_id from core.approval_delegation
                         where tenant_id = :t and delegator_user_id = :u and status = 'ACTIVE'
                           and valid_during @> cast(:d as date)
                           and (process_type_codes is null or :p = any(process_type_codes))
                         order by valid_from desc, id limit 1""")
                .param("t", TenantContext.current().tenantId()).param("u", delegator).param("d", date)
                .param("p", processTypeCode)
                .query((rs, n) -> new Delegation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class)))
                .optional();
    }
}

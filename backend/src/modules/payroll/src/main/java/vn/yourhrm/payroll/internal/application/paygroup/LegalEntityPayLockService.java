package vn.yourhrm.payroll.internal.application.paygroup;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.LegalEntityPayrollLocks;
import vn.yourhrm.payroll.api.LegalEntityPayLocks;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link LegalEntityPayLocks} over {@code pay.pay_group}, {@code pay.payroll_run} and {@code pay.pay_period}; also
 * Core's SPI {@link LegalEntityPayrollLocks} (C-16), with which Core refuses retroactive statutory changes of a legal
 * entity or location inside a locked payroll period (BR-PAY-087).
 */
@Service
public class LegalEntityPayLockService implements LegalEntityPayLocks, LegalEntityPayrollLocks {

    private final PayDb db;
    private final AuthorizationService authz;

    public LegalEntityPayLockService(PayDb db, AuthorizationService authz) {
        this.db = db;
        this.authz = authz;
    }

    /** {@link #status} for a user: {@code pay.paygroup.view} on the legal entity (hidden = 404). */
    @PayTransactional(readOnly = true)
    public Status statusForUser(UUID legalEntityId, LocalDate asOf) {
        if (!authz.can(PayrollPermissions.PAYGROUP_VIEW, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("Legal entity", legalEntityId);
        }
        return status(legalEntityId, asOf);
    }

    /** Core's view (C-16): the latest locked period end of the legal entity. */
    @Override
    @PayTransactional(readOnly = true)
    public Optional<LocalDate> lockedThrough(UUID legalEntityId, LocalDate asOf) {
        return Optional.ofNullable(status(legalEntityId, asOf).lockedThrough());
    }

    private static final String GROUPS = """
            select g.id, g.code,
                   (select p.period_end from pay.payroll_run r
                      join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
                     where r.tenant_id = g.tenant_id and r.pay_group_id = g.id and r.run_type <> 'COMPARISON'
                       and r.status in ('APPROVED','PAID','CLOSED')
                     order by p.period_end desc, r.status limit 1) as locked_through,
                   (select r.status from pay.payroll_run r
                      join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
                     where r.tenant_id = g.tenant_id and r.pay_group_id = g.id and r.run_type <> 'COMPARISON'
                       and r.status in ('APPROVED','PAID','CLOSED')
                     order by p.period_end desc, r.status limit 1) as locked_status,
                   (select p.period_start from pay.payroll_run r
                      join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
                     where r.tenant_id = g.tenant_id and r.pay_group_id = g.id and r.run_type <> 'COMPARISON'
                       and r.unlock_seq > 0 and r.status in ('UNLOCKED','DRAFT','CALCULATED','SUBMITTED','REJECTED')
                     order by p.period_start limit 1) as unlocking_from
              from pay.pay_group g
             where g.tenant_id = :t and g.legal_entity_id = :le
             order by g.code
            """;

    @Override
    @PayTransactional(readOnly = true)
    public Status status(UUID legalEntityId, LocalDate asOf) {
        if (legalEntityId == null || asOf == null) {
            throw ApiException.unprocessable("invalid-lock-query", "The legal entity and the date are required");
        }
        List<GroupLock> groups = db.jdbc().sql(GROUPS)
                .param("t", TenantContext.current().tenantId()).param("le", legalEntityId)
                .query((rs, n) -> {
                    LocalDate from = rs.getObject("unlocking_from", LocalDate.class);
                    return new GroupLock(rs.getObject("id", UUID.class), rs.getString("code"),
                            rs.getObject("locked_through", LocalDate.class), rs.getString("locked_status"),
                            from != null, from);
                }).list();
        LocalDate through = groups.stream().map(GroupLock::lockedThrough).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        return new Status(legalEntityId, asOf, through, through != null && !asOf.isAfter(through),
                groups.stream().anyMatch(GroupLock::unlocking), groups);
    }
}

package vn.yourhrm.payroll.internal.infra.paygroup;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.pay_group_access}: the named users of a confidential pay group (US-PAY-109, BR-PAY-120). Rows are
 * inserted and deleted, never updated; both are row-audited.
 */
@Component
public class PayGroupAccessStore {

    public record AccessRow(UUID id, UUID payGroupId, UUID userAccountId, String note, Instant createdAt,
            UUID createdBy) {
    }

    private final PayDb db;

    public PayGroupAccessStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /**
     * Whether {@code userAccountId} may see the data of the pay group: the group is not confidential, or the user is
     * one of its named users. An unknown group is not visible.
     */
    public boolean visible(UUID payGroupId, UUID userAccountId) {
        return db.jdbc().sql("""
                        select not g.is_confidential or exists (
                                 select 1 from pay.pay_group_access a
                                  where a.tenant_id = g.tenant_id and a.pay_group_id = g.id
                                    and a.user_account_id = :u)
                          from pay.pay_group g where g.tenant_id = :t and g.id = :g""")
                .param("t", tenant()).param("g", payGroupId).param("u", userAccountId).query(Boolean.class)
                .optional().orElse(false);
    }

    /** An ACTIVE assignment of an employment to a pay group the user may not see (BR-PAY-120). */
    public record HiddenSpan(UUID employmentId, UUID payGroupId, LocalDate validFrom, LocalDate validTo) {
    }

    /** The confidential pay groups of the tenant of which {@code userAccountId} is not a named user. */
    public List<UUID> hiddenGroups(UUID userAccountId) {
        return db.jdbc().sql("""
                        select g.id from pay.pay_group g
                         where g.tenant_id = :t and g.is_confidential
                           and not exists (select 1 from pay.pay_group_access a
                                            where a.tenant_id = g.tenant_id and a.pay_group_id = g.id
                                              and a.user_account_id = :u)""")
                .param("t", tenant()).param("u", userAccountId).query(UUID.class).list();
    }

    /**
     * The ACTIVE assignments to one of {@code groups} of the given employments (all employments when {@code null}),
     * whatever their period: the caller decides which periods matter.
     */
    public List<HiddenSpan> spans(Collection<UUID> groups, Collection<UUID> employments) {
        if (groups.isEmpty() || (employments != null && employments.isEmpty())) {
            return List.of();
        }
        List<HiddenSpan> out = new ArrayList<>();
        List<UUID> all = employments == null ? null : List.copyOf(new LinkedHashSet<>(employments));
        int step = 1000;
        for (int i = 0; all == null ? i == 0 : i < all.size(); i += step) {
            var spec = db.jdbc().sql("""
                            select employment_id, pay_group_id, valid_from, valid_to
                              from pay.pay_group_assignment
                             where tenant_id = :t and status = 'ACTIVE' and pay_group_id in (:g)""" + (all == null
                            ? "" : " and employment_id in (:e)"))
                    .param("t", tenant()).param("g", groups);
            if (all != null) {
                spec = spec.param("e", all.subList(i, Math.min(all.size(), i + step)));
            }
            out.addAll(spec.query((rs, n) -> new HiddenSpan(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                    rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class))).list());
            if (all == null) {
                break;
            }
        }
        return out;
    }

    public List<AccessRow> list(UUID payGroupId) {
        return db.jdbc().sql("""
                        select id, pay_group_id, user_account_id, note, created_at, created_by
                          from pay.pay_group_access where tenant_id = :t and pay_group_id = :g
                         order by created_at, id""")
                .param("t", tenant()).param("g", payGroupId)
                .query((rs, n) -> {
                    OffsetDateTime at = rs.getObject(5, OffsetDateTime.class);
                    return new AccessRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getObject(3, UUID.class), rs.getString(4), at == null ? null : at.toInstant(),
                            rs.getObject(6, UUID.class));
                }).list();
    }

    /** Adds the user (idempotent); returns false when already named. */
    public boolean add(UUID payGroupId, UUID userAccountId, String note) {
        return db.jdbc().sql("""
                        insert into pay.pay_group_access (tenant_id, id, pay_group_id, user_account_id, note,
                               created_by)
                        values (:t, :id, :g, :u, :note, :by)
                        on conflict (tenant_id, pay_group_id, user_account_id) do nothing""")
                .param("t", tenant()).param("id", Ids.newId()).param("g", payGroupId).param("u", userAccountId)
                .param("note", note).param("by", TenantContext.current().userAccountId()).update() == 1;
    }

    public boolean remove(UUID payGroupId, UUID userAccountId) {
        return db.jdbc().sql("""
                        delete from pay.pay_group_access
                         where tenant_id = :t and pay_group_id = :g and user_account_id = :u""")
                .param("t", tenant()).param("g", payGroupId).param("u", userAccountId).update() == 1;
    }
}

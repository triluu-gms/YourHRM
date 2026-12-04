package vn.yourhrm.payroll.internal.infra.paygroup;

import java.time.Instant;
import java.time.OffsetDateTime;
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

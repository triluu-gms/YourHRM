package vn.yourhrm.support;

import java.sql.Timestamp;
import vn.yourhrm.shared.auth.api.spi.SupportGrants.Grant;

/**
 * Writes support grants straight into {@code saas.support_grant} (tests only), so Core's support-session gate reads
 * them through the real SaaS registry ({@code SaasSupportGrants}).
 */
public class TestSupportGrants {

    public static void put(Grant g) {
        PostgresTestDatabase.admin().update("""
                insert into saas.support_grant (tenant_id, id, operator_id, operator_display, ticket_ref, modules,
                       access_mode, includes_sensitive, approved_by, valid_from, valid_to, status)
                values (?, ?, ?, 'Test operator', ?, ?, ?, ?, ?, ?, ?, ?)""",
                g.tenantId(), g.id(), g.operatorId(), g.ticketRef(), g.modules().toArray(String[]::new),
                g.readWrite() ? "READ_WRITE" : "READ", g.includesSensitive(), g.approvedBy(),
                Timestamp.from(g.validFrom()), Timestamp.from(g.validTo()), g.status());
    }
}

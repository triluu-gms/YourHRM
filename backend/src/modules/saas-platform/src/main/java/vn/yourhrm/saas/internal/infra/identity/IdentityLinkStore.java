package vn.yourhrm.saas.internal.infra.identity;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * {@code saas.identity_link} (BR-SAAS-044) through its SECURITY DEFINER functions only: the table spans two tenants,
 * the functions check the bound tenant ({@code app.tenant_id}) and the person's identity on every call.
 */
@Repository
public class IdentityLinkStore {

    /** A redeemed link: the account in {@code targetTenantId} now uses the redeeming identity. */
    public record Redeemed(UUID id, UUID targetTenantId, UUID targetUserAccountId, UUID previousIdentityId) {
    }

    /** One link of an identity, with both tenants' names. */
    public record LinkRow(UUID id, UUID homeTenantId, String homeSlug, String homeName, UUID targetTenantId,
            String targetSlug, String targetName, UUID targetUserAccountId, Instant linkedAt) {
    }

    /** Thrown when the database refuses (bad code, same account, already linked). */
    public static final class Refused extends RuntimeException {
        private final String sqlState;

        Refused(String sqlState, String message) {
            super(message);
            this.sqlState = sqlState;
        }

        public String sqlState() {
            return sqlState;
        }
    }

    private final SaasDb saas;

    public IdentityLinkStore(SaasDb saas) {
        this.saas = saas;
    }

    public UUID offer(UUID userAccountId, UUID identityId, String codeHash, int minutes) {
        return saas.jdbc().sql("select saas.identity_link_offer(:u, :i, :h, :m)")
                .param("u", userAccountId).param("i", identityId).param("h", codeHash).param("m", minutes)
                .query(UUID.class).single();
    }

    public Redeemed redeem(String codeHash, UUID identityId) {
        try {
            return saas.jdbc().sql("select * from saas.identity_link_redeem(:h, :i)")
                    .param("h", codeHash).param("i", identityId)
                    .query((rs, n) -> new Redeemed(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getObject(3, UUID.class), rs.getObject(4, UUID.class))).single();
        } catch (DataAccessException e) {
            throw refused(e);
        }
    }

    public List<LinkRow> linksOf(UUID identityId) {
        return saas.jdbc().sql("select * from saas.identity_links_of(:i)").param("i", identityId)
                .query(IdentityLinkStore::row).list();
    }

    /** The bound tenant's own slug and name (the tenant self-read policy). */
    public Optional<String[]> self(UUID tenantId) {
        return saas.jdbc().sql("select slug, name from saas.tenant where id = :id").param("id", tenantId)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).optional();
    }

    public Optional<Redeemed> end(UUID id, UUID identityId, String reason) {
        try {
            return Optional.of(saas.jdbc().sql("select * from saas.identity_link_end(:id, :i, :r)")
                    .param("id", id).param("i", identityId).param("r", reason)
                    .query((rs, n) -> new Redeemed(id, rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getObject(3, UUID.class))).single());
        } catch (DataAccessException e) {
            Refused r = refused(e);
            if ("P0002".equals(r.sqlState())) {
                return Optional.empty();
            }
            throw r;
        }
    }

    private static Refused refused(DataAccessException e) {
        Throwable t = e.getMostSpecificCause();
        String state = t instanceof SQLException sql ? sql.getSQLState() : null;
        return new Refused(state, t.getMessage());
    }

    private static LinkRow row(ResultSet rs, int n) throws SQLException {
        return new LinkRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getObject(8, UUID.class),
                rs.getTimestamp(9).toInstant());
    }
}

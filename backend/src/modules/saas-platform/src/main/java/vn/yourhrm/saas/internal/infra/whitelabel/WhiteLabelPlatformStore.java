package vn.yourhrm.saas.internal.infra.whitelabel;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore.CustomDomain;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore.SenderDomain;

/**
 * Platform-pool reads before a tenant is bound (BR-SAAS-030): host name → tenant for the sign-in page and the edge,
 * and the nightly re-check of every tenant's domains (which may update only the check columns).
 */
@Component
public class WhiteLabelPlatformStore {

    /** A live tenant (TRIAL / ACTIVE / SUSPENDED) found by host name. */
    public record HostTenant(UUID tenantId, String slug, boolean custom) {
    }

    public record TenantSender(UUID tenantId, SenderDomain domain) {
    }

    public record TenantHost(UUID tenantId, CustomDomain domain) {
    }

    private static final String LIVE = "('TRIAL','ACTIVE','SUSPENDED')";

    private final PlatformDb db;

    public WhiteLabelPlatformStore(PlatformDb db) {
        this.db = db;
    }

    public Optional<HostTenant> bySlug(String slug) {
        return db.jdbc().sql("select id, slug from saas.tenant where slug = :s and state in " + LIVE)
                .param("s", slug)
                .query((rs, n) -> new HostTenant(rs.getObject(1, UUID.class), rs.getString(2), false)).optional();
    }

    /** A custom host name the edge may serve: VERIFIED (certificate on its way) or ACTIVE, of a live tenant. */
    public Optional<HostTenant> byCustomHost(String hostname) {
        return db.jdbc().sql("""
                        select t.id, t.slug from saas.tenant_domain d join saas.tenant t on t.id = d.tenant_id
                         where d.hostname = :h and d.status in ('VERIFIED','ACTIVE') and t.state in""" + " " + LIVE)
                .param("h", hostname)
                .query((rs, n) -> new HostTenant(rs.getObject(1, UUID.class), rs.getString(2), true)).optional();
    }

    public Optional<String> slugOf(UUID tenantId) {
        return db.jdbc().sql("select slug from saas.tenant where id = :id").param("id", tenantId)
                .query(String.class).optional();
    }

    public List<TenantSender> senderDomains() {
        return db.jdbc().sql("""
                        select tenant_id, id, domain, local_part, verification_token, dkim_selector, status,
                               ownership_ok, spf_ok, dkim_ok, last_checked_at, last_error, verified_at
                          from saas.mail_sender_domain order by tenant_id""")
                .query((rs, n) -> new TenantSender(rs.getObject("tenant_id", UUID.class),
                        WhiteLabelStore.sender(rs, n)))
                .list();
    }

    public List<TenantHost> customDomains() {
        return db.jdbc().sql("""
                        select tenant_id, id, hostname, verification_token, status, cert_status, cert_expires_at,
                               last_checked_at, last_error, verified_at, activated_at
                          from saas.tenant_domain order by tenant_id""")
                .query((rs, n) -> new TenantHost(rs.getObject("tenant_id", UUID.class),
                        WhiteLabelStore.custom(rs, n)))
                .list();
    }

    public void senderChecked(UUID tenant, UUID id, String status, boolean own, boolean spf, boolean dkim,
            String error) {
        db.jdbc().sql(WhiteLabelStore.SENDER_CHECKED).param("t", tenant).param("id", id).param("st", status)
                .param("o", own).param("spf", spf).param("dkim", dkim).param("e", error).update();
    }

    public void hostChecked(UUID tenant, UUID id, String status, String certStatus, Instant certExpiresAt,
            String error) {
        db.jdbc().sql(WhiteLabelStore.HOST_CHECKED).param("t", tenant).param("id", id).param("st", status)
                .param("cs", certStatus).param("exp", WhiteLabelStore.ts(certExpiresAt)).param("e", error).update();
    }
}

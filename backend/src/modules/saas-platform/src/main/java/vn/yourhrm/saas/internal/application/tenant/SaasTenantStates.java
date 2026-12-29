package vn.yourhrm.saas.internal.application.tenant;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantRealms;
import vn.yourhrm.shared.common.tenancy.TenantStates;

/**
 * {@link TenantStates} from the tenant's own {@code saas.tenant} row (read by {@code yhrm_app_saas} under the
 * tenant's context: the self-read policy, X-02). Cached per tenant for {@code yhrm.saas.tenant-state.ttl} (default
 * 15 s): a transition made on this instance evicts at once, other instances follow within the TTL.
 */
@Service
public class SaasTenantStates implements TenantStates, TenantRealms {

    private final SaasDb db;
    private final TransactionTemplate readTx;
    private final Cache<UUID, Loaded> cache;

    /** One read of the tenant row: its access and its own identity realm (null = shared realm). */
    private record Loaded(TenantAccess access, String realm) {
    }

    public SaasTenantStates(SaasDb db, @Qualifier(SaasDb.TX) PlatformTransactionManager tx,
            @Value("${yhrm.saas.tenant-state.ttl:15s}") Duration ttl) {
        this.db = db;
        this.readTx = new TransactionTemplate(tx);
        this.readTx.setReadOnly(true);
        this.cache = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(ttl).build();
    }

    @Override
    public TenantAccess of(UUID tenantId) {
        return cache.get(tenantId, this::load).access();
    }

    @Override
    public Optional<String> dedicatedRealm(UUID tenantId) {
        return Optional.ofNullable(cache.get(tenantId, this::load).realm());
    }

    public void evict(UUID tenantId) {
        cache.invalidate(tenantId);
    }

    private Loaded load(UUID tenantId) {
        try {
            return TenantContext.callWith(new TenantContext(tenantId, null, "tenant-state", null, null),
                    () -> readTx.execute(st -> db.jdbc().sql("""
                                    select state, suspension_mode, owner_identity_id, identity_realm, maintenance_mode
                                      from saas.tenant where id = :id""")
                            .param("id", tenantId)
                            .query((rs, n) -> {
                                Status s = new Status(rs.getString(1), rs.getString(2));
                                Access access = TenantLifecycle.access(s);
                                if (access == Access.FULL && rs.getString(5) != null) {
                                    // a tier move is frozen (BR-SAAS-022): reads only, jobs paused
                                    access = Access.READ_ONLY;
                                }
                                return new Loaded(new TenantAccess(tenantId, s.state(), s.mode(), access,
                                        rs.getObject(3, UUID.class)), rs.getString(4));
                            })
                            .optional().orElseGet(() -> new Loaded(TenantAccess.unrestricted(tenantId), null))));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

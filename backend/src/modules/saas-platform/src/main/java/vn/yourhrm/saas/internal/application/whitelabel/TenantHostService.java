package vn.yourhrm.saas.internal.application.whitelabel;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService.EffectiveBranding;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelPlatformStore;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelPlatformStore.HostTenant;
import vn.yourhrm.saas.internal.infra.whitelabel.WhiteLabelStore.Logo;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Host name → tenant before anyone signs in (BR-SAAS-030): the default host {@code <slug>.<base domain>} or a custom
 * host name that is VERIFIED / ACTIVE while {@code addon.custom_domain} is on, of a live tenant. The sign-in page uses
 * it for the tenant's branding and to ask Keycloak for that tenant's Organization ({@code organization:<slug>},
 * D-dev3-14); the edge asks {@link #edgeMayIssue} before it obtains a certificate. Answers only the slug and the
 * branding (public on the tenant's own sign-in page anyway), never ids.
 */
@Service
public class TenantHostService {

    static final String PURPOSE = "tenant-host";

    public record HostView(String host, String slug, boolean custom, EffectiveBranding branding) {
    }

    private final WhiteLabelPlatformStore platform;
    private final TransactionTemplate platformTx;
    private final WhiteLabelSettings settings;
    private final WhiteLabelService whiteLabel;
    private final ObjectProvider<Entitlements> entitlements;

    public TenantHostService(WhiteLabelPlatformStore platform,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm, WhiteLabelSettings settings,
            WhiteLabelService whiteLabel, ObjectProvider<Entitlements> entitlements) {
        this.platform = platform;
        this.platformTx = new TransactionTemplate(platformTm);
        this.platformTx.setReadOnly(true);
        this.settings = settings;
        this.whiteLabel = whiteLabel;
        this.entitlements = entitlements;
    }

    public Optional<HostView> resolve(String rawHost) {
        return tenantOf(rawHost).map(t -> new HostView(WhiteLabelSettings.host(rawHost), t.slug(), t.custom(),
                inTenant(t.tenantId(), whiteLabel::effective)));
    }

    public Optional<Logo> logo(String rawHost) {
        return tenantOf(rawHost).flatMap(t -> inTenant(t.tenantId(), whiteLabel::logo));
    }

    /** The edge's question before it obtains or renews a certificate for {@code domain} (on-demand TLS). */
    public boolean edgeMayIssue(String domain) {
        String host = WhiteLabelSettings.host(domain);
        return host != null && !isDefaultHost(host) && tenantOf(host).filter(HostTenant::custom).isPresent();
    }

    private Optional<HostTenant> tenantOf(String rawHost) {
        String host = WhiteLabelSettings.host(rawHost);
        if (host == null || host.isEmpty() || host.length() > 253) {
            return Optional.empty();
        }
        if (isDefaultHost(host)) {
            String slug = host.substring(0, host.length() - settings.baseDomain().length() - 1);
            return platform(() -> platform.bySlug(slug));
        }
        return platform(() -> platform.byCustomHost(host))
                .filter(t -> inTenant(t.tenantId(), () -> {
                    Entitlements e = entitlements.getIfAvailable();
                    return e == null || e.isEnabled(WhiteLabelSettings.CUSTOM_DOMAIN, null);
                }));
    }

    private boolean isDefaultHost(String host) {
        String suffix = "." + settings.baseDomain();
        return host.endsWith(suffix) && host.indexOf('.') == host.length() - suffix.length();
    }

    private <T> Optional<T> platform(Callable<Optional<T>> read) {
        return call(() -> PlatformContext.call(PURPOSE, () -> platformTx.execute(st -> call(read))));
    }

    private static <T> T inTenant(UUID tenant, Callable<T> op) {
        return call(() -> TenantContext.callWith(new TenantContext(tenant, null, PURPOSE, null, null), op));
    }

    private static <T> T call(Callable<T> op) {
        try {
            return op.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

package vn.yourhrm.saas.internal.application.identity;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.identity.SsoJitLinkService.Decision;
import vn.yourhrm.saas.internal.application.identity.SsoJitLinkService.SignIn;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.identity.SsoBrokerLookup;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * D-dev3-15 (3): Keycloak's first-broker-login step asks which existing user a first SSO sign-in belongs to. The
 * broker alias names the tenant (platform lookup); the decision itself is {@link SsoJitLinkService#decide} under that
 * tenant (RLS, audit {@code SSO_LINKED} / {@code SSO_LINK_REJECTED}). Never creates a user. The answer carries the
 * identity only when linked; a refusal carries the reason code (no personal data).
 */
@Service
public class SsoLinkCallbackService {

    /** Linked to {@code identityId} (the Keycloak user), or refused with {@code reason}. */
    public record Answer(boolean linked, UUID identityId, String reason) {
    }

    private static final String PURPOSE = "keycloak-sso-link";
    private static final Pattern BROKER = Pattern.compile("^[a-z0-9][a-z0-9-]{1,79}$");
    private static final Set<String> CLAIMS = Set.of("EMAIL", "UPN", "EMPLOYEE_CODE");

    private final SsoBrokerLookup brokers;
    private final SsoJitLinkService jit;
    private final TransactionTemplate platformTx;

    SsoLinkCallbackService(SsoBrokerLookup brokers, SsoJitLinkService jit,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm) {
        this.brokers = brokers;
        this.jit = jit;
        this.platformTx = new TransactionTemplate(tm);
        this.platformTx.setReadOnly(true);
    }

    public Answer decide(String brokerAlias, String claimType, String claimValue, boolean emailVerified,
            String requestId) {
        if (brokerAlias == null || !BROKER.matcher(brokerAlias).matches()) {
            return new Answer(false, null, "UNKNOWN_CONNECTION");
        }
        if (claimType == null || !CLAIMS.contains(claimType) || claimValue == null || claimValue.length() > 320) {
            return new Answer(false, null, "CLAIM_MISSING");
        }
        Optional<UUID> tenant;
        Decision d;
        try {
            // unattended platform work: no operator, no tenant until the alias names one
            tenant = PlatformContext.call(PURPOSE, () -> platformTx.execute(s -> brokers.tenantOf(brokerAlias)));
            if (tenant == null || tenant.isEmpty()) {
                return new Answer(false, null, "UNKNOWN_CONNECTION");
            }
            TenantContext ctx = new TenantContext(tenant.get(), null, PURPOSE, requestId, null);
            d = TenantContext.callWith(ctx, () -> jit.decide(new SignIn(brokerAlias, claimType, claimValue,
                    emailVerified)));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return d.linked() ? new Answer(true, d.identityId(), null) : new Answer(false, null, d.reason());
    }
}

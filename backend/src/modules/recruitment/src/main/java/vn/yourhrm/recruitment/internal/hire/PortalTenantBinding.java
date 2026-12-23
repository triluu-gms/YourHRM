package vn.yourhrm.recruitment.internal.hire;

import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Runs a candidate portal operation in the tenant the signed token names (checked by {@link PortalTokens#tenantOf}),
 * after checking that Recruitment is enabled for that tenant: the same steps as {@link CandidatePortalService}, for
 * the other portal endpoints (scan upload, D-rec-dev4-03). The operation itself still verifies the token
 * ({@link PortalTokens#verify(String, String)}) inside its Recruitment transaction.
 */
@Component
public class PortalTenantBinding {

    private final PortalTokens tokens;
    private final ObjectProvider<Entitlements> entitlements;

    public PortalTenantBinding(PortalTokens tokens, ObjectProvider<Entitlements> entitlements) {
        this.tokens = tokens;
        this.entitlements = entitlements;
    }

    public <T> T call(String token, Callable<T> op) {
        UUID tenant = tokens.tenantOf(token).orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED,
                "portal-link-invalid", "The link is invalid, expired or was revoked"));
        TenantContext ctx = new TenantContext(tenant, null, "candidate-portal", UUID.randomUUID().toString(), "vi");
        try {
            return TenantContext.callWith(ctx, () -> {
                Entitlements e = entitlements.getIfAvailable();
                if (e != null && e.access(CandidatePortalService.MODULE, null) != Entitlements.Access.ENABLED) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "feature-not-entitled",
                            "Recruitment is not enabled for this employer");
                }
                return op.call();
            });
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}

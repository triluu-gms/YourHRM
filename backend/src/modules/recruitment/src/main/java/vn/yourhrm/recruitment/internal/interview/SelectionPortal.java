package vn.yourhrm.recruitment.internal.interview;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.internal.hire.PortalTokens;
import vn.yourhrm.recruitment.internal.hire.PortalTokens.Verified;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The selection slice's use of the candidate portal (D-rec-dev3-02, BR-REC-034/045/046): the candidate picks an
 * interview slot (link purpose {@code INTERVIEW}) and answers a sent offer (purpose {@code OFFER}) through a magic
 * link instead of a recruiter recording it. Identity is the portal's ({@link PortalTokens}, D-rec-dev4-02), used only
 * through its public methods; the link is bound to one application, so a candidate only ever reaches their own
 * interviews and offers.
 *
 * <p>{@link #issueLink} runs in the caller's Recruitment transaction (proposing slots, sending an offer).
 * {@link #call} is the entry of a portal request: it binds the link's tenant (never the request's), checks the
 * Recruitment entitlement, binds the request origin (client address for the audit and the offer evidence) and runs
 * the work in one Recruitment transaction after the link or session was verified.
 */
@Component
public class SelectionPortal {

    public static final String INTERVIEW = "INTERVIEW";
    public static final String OFFER = "OFFER";
    private static final String MODULE = "module.rec";
    private static final Duration MIN_VALIDITY = Duration.ofHours(1);
    private static final Duration MAX_VALIDITY = Duration.ofDays(60);

    /** The verified caller of a portal request. */
    public record PortalCaller(UUID linkId, UUID candidateId, UUID applicationId, String purpose, String session,
            String clientIp) {
    }

    private final PortalTokens tokens;
    private final AuditLog audit;
    private final ObjectProvider<Entitlements> entitlements;
    private final BusinessClock clock;
    private final TransactionTemplate tx;
    private final String baseUrl;

    SelectionPortal(PortalTokens tokens, AuditLog audit, ObjectProvider<Entitlements> entitlements,
            BusinessClock clock, @Qualifier(RecDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.recruitment.portal.base-url:}") String baseUrl) {
        this.tokens = tokens;
        this.audit = audit;
        this.entitlements = entitlements;
        this.clock = clock;
        this.tx = new TransactionTemplate(tm);
        this.baseUrl = baseUrl == null ? "" : baseUrl.strip();
    }

    /**
     * A link of {@code purpose} for the candidate of the application, valid until {@code until} (at least one hour,
     * at most 60 days). The token travels in the URL fragment ({@code <base-url>#<token>}), which browsers never send
     * to a server, so it does not end up in access logs; without {@code yhrm.recruitment.portal.base-url} the bare
     * token is returned. In the caller's Recruitment transaction; audited without the token.
     */
    public String issueLink(UUID candidateId, UUID applicationId, UUID legalEntityId, String purpose,
            Instant until) {
        Duration validity = Duration.between(clock.now(), until);
        if (validity.compareTo(MIN_VALIDITY) < 0) {
            validity = MIN_VALIDITY;
        } else if (validity.compareTo(MAX_VALIDITY) > 0) {
            validity = MAX_VALIDITY;
        }
        String token = tokens.issue(SelectionContexts.tenant(), candidateId, applicationId, purpose, validity,
                SelectionContexts.currentUser());
        audit.record(new BusinessAction("ISSUE_PORTAL_LINK", "rec", "application", applicationId, legalEntityId,
                Map.of("purpose", purpose)));
        return baseUrl.isEmpty() ? token : baseUrl + "#" + token;
    }

    /**
     * Runs {@code op} for the holder of {@code token} (link or session) when the link was issued for
     * {@code purpose}. 401 when the token is invalid / expired / revoked, 403 {@code portal-purpose} for a link of
     * another purpose, 403 {@code feature-not-entitled} when the employer has no Recruitment.
     */
    public <T> T call(String token, String purpose, String remoteAddress, Function<PortalCaller, T> op) {
        UUID tenant = tokens.tenantOf(token).orElseThrow(SelectionPortal::invalid);
        String requestId = UUID.randomUUID().toString();
        RequestOrigin outer = RequestOrigin.optional().orElse(null);
        String ip = outer != null && outer.clientIp() != null ? outer.clientIp() : remoteAddress;
        RequestOrigin origin = outer != null ? outer : new RequestOrigin(RequestOrigin.UI, ip, null, requestId);
        TenantContext ctx = new TenantContext(tenant, null, "candidate-portal", requestId, "vi");
        try {
            return TenantContext.callWith(ctx, () -> RequestOrigin.callWith(origin, () -> {
                Entitlements e = entitlements.getIfAvailable();
                if (e != null && e.access(MODULE, null) != Entitlements.Access.ENABLED) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "feature-not-entitled",
                            "Recruitment is not enabled for this employer");
                }
                return tx.execute(s -> {
                    Verified v = tokens.verify(token);
                    if (!purpose.equals(v.link().purpose()) || v.link().applicationId() == null) {
                        throw new ApiException(HttpStatus.FORBIDDEN, "portal-purpose",
                                "This link does not open this part of the portal");
                    }
                    return op.apply(new PortalCaller(v.link().id(), v.link().candidateId(),
                            v.link().applicationId(), v.link().purpose(), v.session(), ip));
                });
            }));
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** The client address of the current request, when known (offer response evidence of a recruiter). */
    public static Optional<String> clientIp() {
        return RequestOrigin.optional().map(RequestOrigin::clientIp);
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "portal-link-invalid",
                "The link is invalid, expired or was revoked");
    }
}

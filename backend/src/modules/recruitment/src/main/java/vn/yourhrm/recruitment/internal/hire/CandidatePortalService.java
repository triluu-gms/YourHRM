package vn.yourhrm.recruitment.internal.hire;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.internal.hire.PortalTokens.Verified;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ChecklistView;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ItemView;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The candidate portal (C25 stand-in, BR-REC-048, NFR-REC-011): a candidate without an account opens a magic link,
 * gets a sliding 30-minute session and fills in the pre-boarding checklist. The tenant comes from the signed link
 * (single tenant), never from the request; the module entitlement is checked once the tenant is bound. The candidate
 * sees only their own checklist, masked values and statuses.
 */
@Service
public class CandidatePortalService {

    /** Module entitlement key of Recruitment. */
    public static final String MODULE = "module.rec";

    /** What the candidate sees of an item. */
    public record PortalItem(String code, String nameVi, String nameEn, String valueKind, boolean requiresDocument,
            boolean mandatory, boolean hasValue, String valueLast4, boolean hasDocument, String status,
            String rejectionReason) {
    }

    public record PortalView(String session, String purpose, String preboardingStatus, List<PortalItem> items) {
    }

    private final PortalTokens tokens;
    private final PreboardingService preboarding;
    private final ObjectProvider<Entitlements> entitlements;

    public CandidatePortalService(PortalTokens tokens, PreboardingService preboarding,
            ObjectProvider<Entitlements> entitlements) {
        this.tokens = tokens;
        this.preboarding = preboarding;
        this.entitlements = entitlements;
    }

    /** Opens (link) or continues (session) a portal session. */
    public PortalView open(String token) {
        return inTenant(token, () -> self().openInTenant(token));
    }

    /** Stores a value of the candidate's item. */
    public PortalView submit(String token, String itemCode, String value, Map<String, String> details) {
        return inTenant(token, () -> self().submitInTenant(token, itemCode, value, details));
    }

    @RecTransactional
    public PortalView openInTenant(String token) {
        Verified v = tokens.verify(token, "OPEN");
        return view(v, v.link().applicationId() == null ? null : preboarding.checklistUnchecked(v.link().applicationId()));
    }

    @RecTransactional
    public PortalView submitInTenant(String token, String itemCode, String value, Map<String, String> details) {
        Verified v = tokens.verify(token, "SUBMIT_ITEM");
        if (!"PREBOARDING".equals(v.link().purpose())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "portal-purpose", "This link does not open pre-boarding");
        }
        String status = preboarding.checklistUnchecked(v.link().applicationId()).preboardingStatus();
        if (!List.of("IN_PROGRESS", "READY").contains(status)) {
            throw ApiException.conflict("checklist-not-open", "The pre-boarding checklist is closed");
        }
        return view(v, preboarding.submit(v.link().applicationId(), itemCode, value, details, null));
    }

    private PortalView view(Verified v, ChecklistView c) {
        List<PortalItem> items = c == null ? List.of() : c.items().stream().map(CandidatePortalService::item).toList();
        return new PortalView(v.session(), v.link().purpose(), c == null ? null : c.preboardingStatus(), items);
    }

    private static PortalItem item(ItemView i) {
        return new PortalItem(i.itemTypeCode(), i.nameVi(), i.nameEn(), i.valueKind(), i.requiresDocument(),
                i.mandatory(), i.hasValue(), i.valueLast4(), i.documentId() != null, i.status(), i.rejectionReason());
    }

    private <T> T inTenant(String token, Callable<T> op) {
        UUID tenant = tokens.tenantOf(token).orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED,
                "portal-link-invalid", "The link is invalid, expired or was revoked"));
        TenantContext ctx = new TenantContext(tenant, null, "candidate-portal", UUID.randomUUID().toString(), "vi");
        try {
            return TenantContext.callWith(ctx, () -> {
                Entitlements e = entitlements.getIfAvailable();
                if (e != null && e.access(MODULE, null) != Entitlements.Access.ENABLED) {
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

    private CandidatePortalService self;

    /** Self proxy so the {@link RecTransactional} methods run in a transaction of the bound tenant. */
    @org.springframework.beans.factory.annotation.Autowired
    void setSelf(@org.springframework.context.annotation.Lazy CandidatePortalService self) {
        this.self = self;
    }

    private CandidatePortalService self() {
        return self;
    }
}

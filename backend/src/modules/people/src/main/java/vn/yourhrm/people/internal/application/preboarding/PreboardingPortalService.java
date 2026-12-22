package vn.yourhrm.people.internal.application.preboarding;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.internal.application.preboarding.PreHireService.Invitation;
import vn.yourhrm.people.internal.application.preboarding.PreHireService.InvitationView;
import vn.yourhrm.people.internal.application.preboarding.PreHireService.ItemView;
import vn.yourhrm.people.internal.domain.preboarding.PreboardingCatalogue;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The public side of the pre-hire portal (BR-PPL-061). No JWT: the signed link or session travels in the request body;
 * the tenant comes from the verified token only, then the People entitlement is checked in that tenant. Every answer
 * carries a fresh sliding session. The new hire sees the item list, own values (P3 as last 4 digits only), the
 * rejection reasons and the hire date; nothing else of the employer.
 */
@Service
public class PreboardingPortalService {

    static final String MODULE = "module.hr";

    /** What the portal page shows. */
    public record PortalView(String session, String employeeName, LocalDate hireDate, String status,
            Instant expiresAt, List<PortalItem> items) {
    }

    public record PortalItem(String code, String kind, boolean mandatory, String nameVi, String nameEn,
            String value, String valueLast4, boolean hasDocument, String status, String rejectionReason,
            boolean editable) {
    }

    private final PreboardingTokens tokens;
    private final PreHireService service;
    private final ObjectProvider<Entitlements> entitlements;
    private final BusinessClock clock;
    private PreboardingPortalService self;

    public PreboardingPortalService(PreboardingTokens tokens, PreHireService service,
            ObjectProvider<Entitlements> entitlements, BusinessClock clock) {
        this.tokens = tokens;
        this.service = service;
        this.entitlements = entitlements;
        this.clock = clock;
    }

    @Autowired
    void setSelf(@Lazy PreboardingPortalService self) {
        this.self = self;
    }

    public PortalView open(String token) {
        return inTenant(token, () -> self.openInTenant(token));
    }

    public PortalView value(String token, String code, String value, Boolean consent) {
        return inTenant(token, () -> self.valueInTenant(token, code, value, consent));
    }

    public PortalView document(String token, String code, String fileName, String mediaType, byte[] content) {
        return inTenant(token, () -> self.documentInTenant(token, code, fileName, mediaType, content));
    }

    public PortalView submit(String token) {
        return inTenant(token, () -> self.submitInTenant(token));
    }

    @HrTransactional
    public PortalView openInTenant(String token) {
        Invitation inv = verify(token);
        return view(inv);
    }

    @HrTransactional
    public PortalView valueInTenant(String token, String code, String value, Boolean consent) {
        Invitation inv = verify(token);
        service.portalValue(inv, code, value, consent);
        return view(inv);
    }

    @HrTransactional
    public PortalView documentInTenant(String token, String code, String fileName, String mediaType, byte[] content) {
        Invitation inv = verify(token);
        service.portalDocument(inv, code, fileName, mediaType, content);
        return view(inv);
    }

    @HrTransactional
    public PortalView submitInTenant(String token) {
        Invitation inv = verify(token);
        service.portalSubmit(inv);
        return view(service.invitation(inv.id()).orElseThrow());
    }

    private Invitation verify(String token) {
        PreboardingTokens.Parsed p = tokens.parse(token).orElseThrow(PreboardingTokens::invalid);
        Invitation inv = service.invitation(p.invitationId()).orElseThrow(PreboardingTokens::invalid);
        Instant now = clock.now();
        if (!PreboardingCatalogue.portalOpen(inv.status()) || inv.expiresAt() == null
                || !now.isBefore(inv.expiresAt())) {
            throw PreboardingTokens.invalid();
        }
        if (p.session()) {
            if (now.getEpochSecond() - p.lastActivity() > inv.idleSeconds()) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "portal-session-expired",
                        "The session expired after inactivity; open the link again");
            }
        } else if (!PreboardingTokens.secretMatches(inv.secretSha256(), p.secret())) {
            throw PreboardingTokens.invalid();
        }
        service.touch(inv.id());
        return inv;
    }

    private PortalView view(Invitation inv) {
        InvitationView v = service.portalView(inv.id());
        boolean open = PreboardingCatalogue.portalOpen(v.status());
        List<PortalItem> items = v.items().stream().map((ItemView i) -> new PortalItem(i.code(), i.kind(),
                i.mandatory(), i.nameVi(), i.nameEn(),
                PreboardingCatalogue.SENSITIVE.equals(i.kind()) ? null : i.valueText(), i.valueLast4(),
                i.documentId() != null, i.status(), i.rejectionReason(),
                open && PreboardingCatalogue.editable(i.status()))).toList();
        return new PortalView(tokens.session(TenantContext.current().tenantId(), inv.id(), clock.now()),
                v.employeeName(), v.hireDate(), v.status(), v.expiresAt(), items);
    }

    private <T> T inTenant(String token, Callable<T> op) {
        UUID tenant = tokens.parse(token).map(PreboardingTokens.Parsed::tenantId)
                .orElseThrow(PreboardingTokens::invalid);
        TenantContext ctx = new TenantContext(tenant, null, "preboarding-portal", UUID.randomUUID().toString(), "vi");
        try {
            return TenantContext.callWith(ctx, () -> {
                Entitlements e = entitlements.getIfAvailable();
                if (e != null && e.access(MODULE, null) != Entitlements.Access.ENABLED) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "feature-not-entitled",
                            "The HR module is not enabled for this employer");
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

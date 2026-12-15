package vn.yourhrm.saas.internal.application.billing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.domain.billing.DunningPolicy;
import vn.yourhrm.saas.internal.domain.billing.DunningPolicy.Step;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.Profile;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Contract billing terms of a tenant (BR-SAAS-014 payment terms, BR-SAAS-017 dunning steps "configurable per
 * contract"): NULL values fall back to the platform defaults ({@code yhrm.saas.billing.payment-terms-days},
 * {@link DunningPolicy#DEFAULT}).
 */
@Service
public class BillingProfileService {

    public record ProfileInput(Integer paymentTermsDays, List<Step> dunningSteps) {
    }

    public record ProfileView(UUID tenantId, Integer paymentTermsDays, int effectivePaymentTermsDays,
            List<Step> dunningSteps, List<Step> effectiveDunningSteps, java.time.Instant dunningSuspendedAt) {
    }

    private final InvoiceStore store;
    private final CommercialStore commercial;
    private final PlatformAudit audit;
    private final JsonMapper json;
    private final int defaultTerms;

    public BillingProfileService(InvoiceStore store, CommercialStore commercial, PlatformAudit audit, JsonMapper json,
            @Value("${yhrm.saas.billing.payment-terms-days:15}") int defaultTerms) {
        this.store = store;
        this.commercial = commercial;
        this.audit = audit;
        this.json = json;
        this.defaultTerms = defaultTerms;
    }

    @PlatformTransactional(readOnly = true)
    public ProfileView get(UUID tenantId) {
        commercial.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        return view(tenantId);
    }

    @PlatformTransactional
    public ProfileView save(UUID tenantId, ProfileInput in) {
        commercial.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        if (in == null) {
            throw ApiException.unprocessable("invalid-billing-profile", "A body is required");
        }
        if (in.paymentTermsDays() != null && (in.paymentTermsDays() < 0 || in.paymentTermsDays() > 120)) {
            throw ApiException.unprocessable("invalid-billing-profile", "paymentTermsDays is between 0 and 120");
        }
        String steps = null;
        if (in.dunningSteps() != null) {
            try {
                steps = json.writeValueAsString(DunningPolicy.validate(in.dunningSteps()));
            } catch (IllegalArgumentException e) {
                throw ApiException.unprocessable("invalid-dunning-steps", e.getMessage());
            }
        }
        store.upsertProfile(tenantId, in.paymentTermsDays(), steps, PlatformContext.operatorId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("paymentTermsDays", in.paymentTermsDays());
        detail.put("dunningSteps", in.dunningSteps() == null ? "default" : steps);
        audit.record("BILLING_PROFILE_CHANGED", tenantId, detail);
        return view(tenantId);
    }

    /** The dunning steps that apply to the tenant (contract or default). */
    public List<Step> steps(UUID tenantId) {
        return store.profile(tenantId).map(Profile::dunningSteps).map(this::parse).orElse(DunningPolicy.DEFAULT);
    }

    private List<Step> parse(String text) {
        return json.readValue(text, new TypeReference<List<Step>>() {
        });
    }

    private ProfileView view(UUID tenantId) {
        Profile p = store.profile(tenantId).orElse(new Profile(null, null, null));
        List<Step> own = p.dunningSteps() == null ? null : parse(p.dunningSteps());
        return new ProfileView(tenantId, p.paymentTermsDays(),
                p.paymentTermsDays() == null ? defaultTerms : p.paymentTermsDays(), own,
                own == null ? DunningPolicy.DEFAULT : own, p.dunningSuspendedAt());
    }
}

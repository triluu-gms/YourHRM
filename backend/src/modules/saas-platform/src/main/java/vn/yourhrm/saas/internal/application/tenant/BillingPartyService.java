package vn.yourhrm.saas.internal.application.tenant;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.BillingParty;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Billing parties of a tenant (BR-SAAS-002, US-SAAS-003): buyer MST, name, address and e-invoice receiver, linked to
 * Core legal entities by id (soft reference; Core stays the source of the legal-entity master and enforces the plan's
 * legal-entity limit when it creates one). Operator back-office; row-audited under the operator.
 */
@Service
public class BillingPartyService {

    private static final Pattern MST = Pattern.compile("^[0-9]{10}(-[0-9]{3})?$|^[0-9]{12}$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    public record BillingPartyInput(String buyerTaxCode, String buyerName, String buyerAddress, String einvoiceEmail,
            String einvoiceReceiver, Boolean active, List<UUID> legalEntityIds) {
    }

    private final TenantStore store;

    public BillingPartyService(TenantStore store) {
        this.store = store;
    }

    static void check(String taxCode, String name, String address, String email) {
        if (taxCode == null || !MST.matcher(taxCode.strip()).matches()) {
            throw ApiException.unprocessable("invalid-tax-code",
                    "buyerTaxCode is a VN tax code of 10, 10-3 or 12 digits");
        }
        if (name == null || name.isBlank() || address == null || address.isBlank()) {
            throw ApiException.unprocessable("invalid-billing-party", "buyerName and buyerAddress are required");
        }
        if (email != null && !EMAIL.matcher(email.strip()).matches()) {
            throw ApiException.unprocessable("invalid-email", "einvoiceEmail is not an e-mail address");
        }
    }

    @PlatformTransactional(readOnly = true)
    public List<BillingParty> list(UUID tenantId) {
        requireTenant(tenantId);
        return store.billingParties(tenantId);
    }

    /** Creates a party inside the caller's platform transaction (provisioning) or its own. */
    @PlatformTransactional
    public UUID create(UUID tenantId, BillingParty p) {
        check(p.buyerTaxCode(), p.buyerName(), p.buyerAddress(), p.einvoiceEmail());
        try {
            return store.insertBillingParty(tenantId, p, PlatformContext.operatorId());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("billing-party-exists",
                    "An active billing party with tax code " + p.buyerTaxCode() + " already exists");
        }
    }

    @PlatformTransactional
    public List<BillingParty> add(UUID tenantId, BillingPartyInput in) {
        requireTenant(tenantId);
        UUID id = create(tenantId, toParty(in));
        if (in.legalEntityIds() != null) {
            store.linkLegalEntities(tenantId, id, in.legalEntityIds(), PlatformContext.operatorId());
        }
        return store.billingParties(tenantId);
    }

    /** Replaces the party's fields and, when given, the legal entities it pays for. */
    @PlatformTransactional
    public List<BillingParty> update(UUID tenantId, UUID partyId, BillingPartyInput in, int expectedVersion) {
        requireTenant(tenantId);
        BillingParty p = toParty(in);
        check(p.buyerTaxCode(), p.buyerName(), p.buyerAddress(), p.einvoiceEmail());
        store.billingParties(tenantId).stream().filter(x -> x.id().equals(partyId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("billing party", partyId));
        try {
            if (!store.updateBillingParty(tenantId, partyId, p, expectedVersion, PlatformContext.operatorId())) {
                throw ApiException.conflict("stale-version", "The billing party was changed; reload and retry");
            }
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("billing-party-exists",
                    "An active billing party with tax code " + p.buyerTaxCode() + " already exists");
        }
        if (in.legalEntityIds() != null) {
            store.linkLegalEntities(tenantId, partyId, in.legalEntityIds(), PlatformContext.operatorId());
        }
        return store.billingParties(tenantId);
    }

    private static BillingParty toParty(BillingPartyInput in) {
        if (in == null) {
            throw ApiException.unprocessable("invalid-billing-party", "A body is required");
        }
        return new BillingParty(null, in.buyerTaxCode() == null ? null : in.buyerTaxCode().strip(), in.buyerName(),
                in.buyerAddress(), in.einvoiceEmail(), in.einvoiceReceiver(), !Boolean.FALSE.equals(in.active()), 0,
                List.of());
    }

    private void requireTenant(UUID tenantId) {
        store.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
    }
}

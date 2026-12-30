package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A subscription invoice of the tenant was issued, paid, replaced or adjusted (BR-SAAS-014..016, Phase 2). Pointer
 * only (D7): no amount, no buyer data; consumers read the invoice through the SaaS API.
 *
 * @param kind   ORIGINAL | ADJUSTMENT | REPLACEMENT
 * @param status ISSUED | PAID | REPLACED | ADJUSTED
 */
public record InvoiceStatusChanged(UUID tenantId, UUID invoiceId, String kind, String status, LocalDate effectiveDate)
        implements SaasEvent {

    public static final String TYPE = "saas.InvoiceStatusChanged";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public String aggregateType() {
        return "invoice";
    }

    @Override
    public UUID aggregateId() {
        return invoiceId;
    }
}

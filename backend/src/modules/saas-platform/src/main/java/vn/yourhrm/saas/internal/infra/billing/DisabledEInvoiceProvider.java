package vn.yourhrm.saas.internal.infra.billing;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider;

/**
 * E-invoicing switched off ({@code yhrm.saas.billing.einvoice.provider=none}): the production setting until a certified
 * provider is contracted (SAAS-P2C-09). Every issue is refused, so the invoice stays a draft; nothing pretends to have
 * been issued.
 */
@Component
@ConditionalOnProperty(name = "yhrm.saas.billing.einvoice.provider", havingValue = "none")
public class DisabledEInvoiceProvider implements EInvoiceProvider {

    @Override
    public String code() {
        return "NONE";
    }

    @Override
    public Issued issue(Request request) {
        throw new ProviderException("e-invoicing is not configured (no certified provider): the invoice stays a draft");
    }
}

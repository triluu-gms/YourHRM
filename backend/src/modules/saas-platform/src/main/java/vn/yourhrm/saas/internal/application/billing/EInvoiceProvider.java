package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Port to a certified VN e-invoice provider (BR-SAAS-014/015; Decree 123/2020 as amended by Decree 70/2025, Circular
 * 78/2021, 32/2025 [verify-legal]). The provider signs the invoice, obtains the tax authority's code where required and
 * returns the series (ky hieu), the number and the lookup code. Corrections are new invoices that reference the
 * original: ADJUSTMENT (hoa don dieu chinh: signed amounts) or REPLACEMENT (hoa don thay the: full content). Adapters:
 * {@code DevEInvoiceProvider} (dev / test stub, no network); real ones (VNPT, Viettel, MISA, BKAV …) implement this
 * interface and are selected by {@code yhrm.saas.billing.einvoice.provider}.
 */
public interface EInvoiceProvider {

    /** Adapter code stored on the invoice ({@code einvoice_provider}). */
    String code();

    record Party(String taxCode, String name, String address, String email) {
    }

    record LineItem(int lineNo, String description, BigDecimal quantity, BigDecimal unitPrice, BigDecimal amount,
            String vatCategory, BigDecimal vatRate) {
    }

    /** The invoice an ADJUSTMENT or REPLACEMENT refers to, and the reason agreed with the buyer. */
    record Reference(String series, String number, LocalDate issueDate, String reason) {
    }

    /** {@code kind}: ORIGINAL, ADJUSTMENT or REPLACEMENT; amounts in {@code currency} (VND). */
    record Request(String internalNo, String kind, LocalDate issueDate, Party buyer, List<LineItem> lines,
            BigDecimal subtotal, BigDecimal vat, BigDecimal total, String currency, Reference original,
            Series series) {
    }

    /**
     * The seller's registered template / series for the issue year (D-dev1-10 [verify-legal]); null = the provider's
     * default. The number is always assigned by the provider.
     */
    record Series(String sellerTaxCode, String templateNo, String series, boolean withTaxAuthorityCode) {
    }

    record Issued(String series, String number, String taxAuthorityCode, String lookupCode) {
    }

    /** The provider refused or could not be reached; the invoice stays a draft and can be issued again. */
    class ProviderException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ProviderException(String message) {
            super(message);
        }
    }

    Issued issue(Request request);
}

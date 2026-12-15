package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/**
 * Port to an online payment gateway (BR-SAAS-016: VNPay, MoMo, ZaloPay, card acquirers …). The gateway hosts the
 * checkout page; the result reaches us as a server-to-server callback whose signature the adapter checks, so the
 * payer's browser is never trusted. Adapters: {@code DevPaymentGateway} (dev / test stub, HMAC-SHA256 with a local
 * secret); real ones implement this interface and are chosen by {@code yhrm.saas.billing.payment.provider}.
 */
public interface PaymentGateway {

    /** Adapter code stored on the payment ({@code provider}) and used in the callback path. */
    String code();

    /** {@code amount} in VND; {@code reference} = the invoice's payment reference. */
    record CheckoutRequest(UUID paymentId, String invoiceNo, String reference, BigDecimal amount, String returnUrl) {
    }

    record Checkout(String providerTxnId, String checkoutUrl) {
    }

    /** {@code status}: SUCCEEDED or FAILED. */
    record CallbackResult(String providerTxnId, String status, BigDecimal amount, String failure) {
    }

    /** The callback was not signed by the gateway or cannot be read. */
    class InvalidCallbackException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public InvalidCallbackException(String message) {
            super(message);
        }
    }

    Checkout start(CheckoutRequest request);

    /** Verifies and reads a callback ({@code headers} lower-case names). */
    CallbackResult verify(String body, Map<String, String> headers);
}

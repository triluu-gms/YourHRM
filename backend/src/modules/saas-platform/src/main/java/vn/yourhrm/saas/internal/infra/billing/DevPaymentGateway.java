package vn.yourhrm.saas.internal.infra.billing;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.billing.PaymentGateway;

/**
 * Development / test stand-in of the payment gateway (BR-SAAS-016): no network. The checkout URL points at a local
 * page; the callback body is {@code {"txnId":..,"status":"SUCCEEDED"|"FAILED","amount":..}} signed in header
 * {@code x-signature} = hex HMAC-SHA256 of the body with {@code yhrm.saas.billing.payment.dev-secret}. Active while
 * {@code yhrm.saas.billing.payment.provider} is {@code dev} (the default until a real adapter exists).
 */
@Component
@ConditionalOnProperty(name = "yhrm.saas.billing.payment.provider", havingValue = "dev", matchIfMissing = true)
public class DevPaymentGateway implements PaymentGateway {

    private final byte[] secret;
    private final JsonMapper json;

    public DevPaymentGateway(@Value("${yhrm.saas.billing.payment.dev-secret:dev-payment-secret}") String secret,
            JsonMapper json) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.json = json;
    }

    @Override
    public String code() {
        return "DEV";
    }

    @Override
    public Checkout start(CheckoutRequest r) {
        String txn = "DEV-" + r.paymentId();
        return new Checkout(txn, "/dev-pay/" + txn + "?amount=" + r.amount().toBigInteger() + "&ref=" + r.reference());
    }

    @Override
    public CallbackResult verify(String body, Map<String, String> headers) {
        String given = headers.get("x-signature");
        if (given == null || body == null
                || !MessageDigest.isEqual(sign(body).getBytes(StandardCharsets.UTF_8),
                        given.strip().toLowerCase().getBytes(StandardCharsets.UTF_8))) {
            throw new InvalidCallbackException("Bad or missing signature");
        }
        JsonNode n;
        try {
            n = json.readTree(body);
        } catch (RuntimeException e) {
            throw new InvalidCallbackException("Unreadable callback body");
        }
        if (!n.hasNonNull("txnId") || !n.hasNonNull("status") || !n.hasNonNull("amount")) {
            throw new InvalidCallbackException("txnId, status and amount are required");
        }
        String status = "SUCCEEDED".equals(n.get("status").asString()) ? "SUCCEEDED" : "FAILED";
        return new CallbackResult(n.get("txnId").asString(), status, new BigDecimal(n.get("amount").asString()),
                status.equals("FAILED") ? n.path("reason").asString("declined") : null);
    }

    /** The signature the gateway would send for {@code body} (tests, the dev checkout page). */
    public String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

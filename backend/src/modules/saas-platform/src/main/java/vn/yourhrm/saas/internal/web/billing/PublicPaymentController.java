package vn.yourhrm.saas.internal.web.billing;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.RequestEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.billing.PaymentService;
import vn.yourhrm.saas.internal.infra.billing.PaymentStore.PaymentRow;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/** Server-to-server callbacks of the payment gateways (BR-SAAS-016): anonymous, authenticated by their signature. */
@RestController
@RequestMapping("/api/v1/public/payments")
class PublicPaymentController {

    record Ack(String status) {
    }

    private final PaymentService payments;

    PublicPaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @PostMapping("/{provider}/callback")
    @PublicEndpoint(reason = "Called by the payment gateway, which signs the body; the adapter verifies the signature")
    public Ack callback(@PathVariable String provider, RequestEntity<String> request) throws Exception {
        // the gateway's signature header only (never a tenant or user: those come from the payment row)
        String body = request.getBody() == null ? "" : request.getBody();
        Map<String, String> h = new HashMap<>();
        request.getHeaders().forEach((k, v) -> h.put(k.toLowerCase(Locale.ROOT), v.isEmpty() ? null : v.getFirst()));
        PaymentRow p = PlatformContext.call("payment-callback", () -> payments.callback(provider, body, h));
        return new Ack(p.status());
    }
}

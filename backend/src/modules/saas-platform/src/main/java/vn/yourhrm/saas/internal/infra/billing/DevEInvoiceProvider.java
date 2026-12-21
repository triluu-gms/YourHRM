package vn.yourhrm.saas.internal.infra.billing;

import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider;

/**
 * Development / test stand-in of the e-invoice provider (BR-SAAS-014): no network, numbers from a counter, series
 * {@code 1C<yy>TYH} (1 = VAT invoice, C = with tax-authority code, T = registered by the seller) [verify-legal], a
 * random tax-authority code. {@link #failNext} makes the next call fail, {@link #requests} lists what was sent.
 * Active while {@code yhrm.saas.billing.einvoice.provider} is {@code dev} (the default until a real adapter exists).
 */
@Component
@ConditionalOnProperty(name = "yhrm.saas.billing.einvoice.provider", havingValue = "dev", matchIfMissing = true)
public class DevEInvoiceProvider implements EInvoiceProvider {

    private final AtomicLong numbers = new AtomicLong(System.currentTimeMillis() % 1_000_000L);
    private final AtomicBoolean failNext = new AtomicBoolean();
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    @Override
    public String code() {
        return "DEV";
    }

    @Override
    public Issued issue(Request request) {
        if (failNext.getAndSet(false)) {
            throw new ProviderException("DEV provider: simulated refusal");
        }
        if (request.buyer() == null || request.buyer().taxCode() == null || request.lines().isEmpty()) {
            throw new ProviderException("DEV provider: buyer tax code and at least one line are required");
        }
        requests.add(request);
        String yy = String.valueOf(request.issueDate().getYear()).substring(2);
        String code = "M1-" + yy + "-" + HexFormat.of().withUpperCase()
                .formatHex(UUID.randomUUID().toString().getBytes(), 0, 6);
        return new Issued("1C" + yy + "TYH", String.format("%08d", numbers.incrementAndGet()), code,
                "YH" + Long.toString(numbers.get(), 36).toUpperCase());
    }

    public void failNext() {
        failNext.set(true);
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }
}

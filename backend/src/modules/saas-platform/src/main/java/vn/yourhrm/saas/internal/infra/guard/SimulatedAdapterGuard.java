package vn.yourhrm.saas.internal.infra.guard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider;
import vn.yourhrm.saas.internal.application.billing.PaymentGateway;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector;
import vn.yourhrm.saas.internal.application.messaging.MessagingProvider;

/**
 * Refuses to start a production profile with a fake adapter of a port whose vendor is still pending (SAAS-P2C-09, after
 * {@code ApiCredentialProviderGuard}, D-dev4-01): the dev e-invoice provider, the dev payment gateway, the simulated
 * SMS / Zalo ZNS / push providers and the connector stubs (I-VAN, bank, accounting, e-signature). A fake would report
 * "issued" / "sent" / "declared" without anything leaving YourHRM. Production switches the feature off instead
 * ({@code yhrm.saas.billing.einvoice.provider=none}, {@code yhrm.saas.billing.payment.provider=none},
 * {@code yhrm.saas.messaging.simulated-providers=false}, {@code yhrm.saas.integration.stub-connectors=false}) until a
 * live adapter exists. VNeID has no adapter at all (People's {@code VneidConnector} is absent: verification refused).
 * Checked once every singleton exists, so beans declared by {@code @Bean} methods are seen by their real type.
 */
@Component
public class SimulatedAdapterGuard implements SmartInitializingSingleton {

    private static final Set<String> PRODUCTION = Set.of("prod", "production");

    private final Environment env;
    private final ObjectProvider<EInvoiceProvider> einvoice;
    private final ObjectProvider<PaymentGateway> payment;
    private final ObjectProvider<MessagingProvider> messaging;
    private final ObjectProvider<IntegrationConnector> connectors;

    SimulatedAdapterGuard(Environment env, ObjectProvider<EInvoiceProvider> einvoice,
            ObjectProvider<PaymentGateway> payment, ObjectProvider<MessagingProvider> messaging,
            ObjectProvider<IntegrationConnector> connectors) {
        this.env = env;
        this.einvoice = einvoice;
        this.payment = payment;
        this.messaging = messaging;
        this.connectors = connectors;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!production(env)) {
            return;
        }
        List<String> fakes = fakes();
        if (!fakes.isEmpty()) {
            throw new IllegalStateException("Fake adapters must not run under a production profile (SAAS-P2C-09): "
                    + fakes + ". Switch the feature off (yhrm.saas.billing.einvoice.provider=none, "
                    + "yhrm.saas.billing.payment.provider=none, yhrm.saas.messaging.simulated-providers=false, "
                    + "yhrm.saas.integration.stub-connectors=false) until a live adapter is configured");
        }
    }

    /** The fake adapters registered in this context (whatever the profile). */
    public List<String> fakes() {
        List<String> out = new ArrayList<>();
        einvoice.orderedStream().filter(p -> "DEV".equalsIgnoreCase(p.code()))
                .forEach(p -> out.add("einvoice:" + p.code()));
        payment.orderedStream().filter(p -> "DEV".equalsIgnoreCase(p.code()))
                .forEach(p -> out.add("payment:" + p.code()));
        messaging.orderedStream().filter(p -> p.descriptor().simulated())
                .forEach(p -> out.add("messaging:" + p.descriptor().code()));
        connectors.orderedStream().filter(c -> c.descriptor().stub())
                .forEach(c -> out.add("connector:" + c.descriptor().code()));
        return out;
    }

    static boolean production(Environment env) {
        return Arrays.stream(env.getActiveProfiles()).anyMatch(p -> PRODUCTION.contains(p.toLowerCase(Locale.ROOT)));
    }
}

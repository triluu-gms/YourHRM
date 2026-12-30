package vn.yourhrm.saas.internal.infra.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider;
import vn.yourhrm.saas.internal.application.billing.PaymentGateway;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector;
import vn.yourhrm.saas.internal.application.messaging.MessagingProvider;
import vn.yourhrm.saas.internal.infra.billing.DevEInvoiceProvider;
import vn.yourhrm.saas.internal.infra.billing.DisabledEInvoiceProvider;

/** SAAS-P2C-09: a production profile never starts with a fake adapter of a pending vendor. */
class SimulatedAdapterGuardTest {

    static SimulatedAdapterGuard guard(String profile, Object... beans) {
        StaticListableBeanFactory f = new StaticListableBeanFactory();
        for (int i = 0; i < beans.length; i++) {
            f.addBean("b" + i, beans[i]);
        }
        MockEnvironment env = new MockEnvironment();
        if (profile != null) {
            env.setActiveProfiles(profile);
        }
        return new SimulatedAdapterGuard(env, f.getBeanProvider(EInvoiceProvider.class),
                f.getBeanProvider(PaymentGateway.class), f.getBeanProvider(MessagingProvider.class),
                f.getBeanProvider(IntegrationConnector.class));
    }

    static MessagingProvider sms(boolean simulated) {
        return new MessagingProvider() {
            @Override
            public Descriptor descriptor() {
                return new Descriptor(simulated ? "sim-sms" : "live-sms", "SMS", "SMS", "SMS", simulated, "VN",
                        List.of());
            }

            @Override
            public String send(Outgoing message) {
                return "x";
            }
        };
    }

    @Test
    void productionRefusesEveryFakeAndNamesThem() {
        SimulatedAdapterGuard g = guard("prod", new DevEInvoiceProvider(), sms(true), sms(false));
        assertThat(g.fakes()).containsExactlyInAnyOrder("einvoice:DEV", "messaging:sim-sms");
        assertThatThrownBy(g::afterSingletonsInstantiated).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SAAS-P2C-09").hasMessageContaining("einvoice:DEV")
                .hasMessageContaining("yhrm.saas.billing.einvoice.provider=none");
    }

    @Test
    void productionStartsWithTheFeaturesSwitchedOff() {
        assertThatCode(() -> guard("production", new DisabledEInvoiceProvider(), sms(false))
                .afterSingletonsInstantiated()).doesNotThrowAnyException();
        assertThatThrownBy(() -> new DisabledEInvoiceProvider().issue(null))
                .isInstanceOf(EInvoiceProvider.ProviderException.class);
    }

    @Test
    void devAndTestKeepTheFakes() {
        assertThatCode(() -> guard(null, new DevEInvoiceProvider(), sms(true)).afterSingletonsInstantiated())
                .doesNotThrowAnyException();
        assertThatCode(() -> guard("dev", new DevEInvoiceProvider()).afterSingletonsInstantiated())
                .doesNotThrowAnyException();
    }
}

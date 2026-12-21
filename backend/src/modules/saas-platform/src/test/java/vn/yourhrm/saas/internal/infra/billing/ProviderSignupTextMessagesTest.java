package vn.yourhrm.saas.internal.infra.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Field;
import vn.yourhrm.saas.internal.application.messaging.MessagingProvider;

/** D-dev1-15: the sign-up code goes through a Vietnam-hosted SMS provider, as the platform's own brandname. */
class ProviderSignupTextMessagesTest {

    static final class Recording implements MessagingProvider {
        final Descriptor d;
        final List<Outgoing> sent = new ArrayList<>();

        Recording(String code, String channel, String residency) {
            d = new Descriptor(code, channel, code, code, true, residency,
                    List.of(new Field("apiKey", "API key", "API key", true)));
        }

        @Override
        public Descriptor descriptor() {
            return d;
        }

        @Override
        public String send(Outgoing message) {
            sent.add(message);
            return "m-" + sent.size();
        }
    }

    private static MockEnvironment env() {
        return new MockEnvironment().withProperty("yhrm.saas.signup.sms-credentials.apiKey", "k-1");
    }

    @Test
    void sendsThroughTheNamedProviderAsThePlatformBrandname() {
        Recording sms = new Recording("vn-sms", "SMS", "VN");
        var port = new ProviderSignupTextMessages(List.of(new Recording("push", "PUSH", "OUTSIDE_VN"), sms), env(),
                "vn-sms", " YOURHRM ");
        port.send("0912345678", "Ma xac minh: 123456");
        assertThat(sms.sent).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo("0912345678");
            assertThat(m.senderName()).isEqualTo("YOURHRM");
            assertThat(m.credentials()).containsEntry("apiKey", "k-1");
        });
    }

    @Test
    void refusesAMissingOrForeignProviderNoBrandnameOrMissingCredentials() {
        List<MessagingProvider> ps = List.of(new Recording("vn-sms", "SMS", "VN"),
                new Recording("abroad-sms", "SMS", "OUTSIDE_VN"), new Recording("zns", "ZALO_ZNS", "VN"));
        assertThatThrownBy(() -> new ProviderSignupTextMessages(ps, env(), "nope", "B"))
                .hasMessageContaining("no messaging provider");
        assertThatThrownBy(() -> new ProviderSignupTextMessages(ps, env(), "abroad-sms", "B"))
                .hasMessageContaining("hosted in Vietnam");
        assertThatThrownBy(() -> new ProviderSignupTextMessages(ps, env(), "zns", "B"))
                .hasMessageContaining("SMS provider");
        assertThatThrownBy(() -> new ProviderSignupTextMessages(ps, env(), "vn-sms", " "))
                .hasMessageContaining("brandname");
        assertThatThrownBy(() -> new ProviderSignupTextMessages(ps, new MockEnvironment(), "vn-sms", "B"))
                .hasMessageContaining("sms-credentials.apiKey");
    }
}

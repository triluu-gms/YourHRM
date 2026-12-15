package vn.yourhrm.saas.internal.application.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.error.ApiException;

/** D-dev4-15: a connector calls only the hosts of its allow-list, and only after the SSRF checks of D-dev4-08. */
class ConnectorEgressTest {

    static final OutboundUrlPolicy.Resolver DNS = host -> switch (host) {
        case "api.vendor.vn", "sandbox.api.vendor.vn" -> new InetAddress[] {InetAddress.getByName("203.113.1.10")};
        case "rebind.vendor.vn" -> new InetAddress[] {InetAddress.getByName("10.0.0.5")};
        default -> new InetAddress[] {InetAddress.getByName("198.51.100.7")};
    };

    final ConnectorEgress egress = new ConnectorEgress(List.of("api.vendor.vn", "*.api.vendor.vn",
            "rebind.vendor.vn"), new OutboundUrlPolicy(false, List.of(), DNS));

    @Test
    void allowsListedHostsAndReturnsTheCheckedAddresses() throws Exception {
        ConnectorEgress.Allowed a = egress.allow("https://api.vendor.vn/v1/journals");
        assertThat(a.uri().getHost()).isEqualTo("api.vendor.vn");
        assertThat(a.addresses()).containsExactly(InetAddress.getByName("203.113.1.10"));
        assertThat(egress.allow("https://SANDBOX.api.vendor.vn/x").addresses()).hasSize(1);
    }

    @Test
    void refusesHostsOutsideTheList() {
        for (String url : new String[] {"https://evil.example.com/x", "https://vendor.vn/x",
                "https://api.vendor.vn.evil.com/x", "https://xapi.vendor.vn/x"}) {
            assertThatThrownBy(() -> egress.allow(url)).as(url).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("egress-not-allowed");
        }
        assertThat(new ConnectorEgress(List.of(), new OutboundUrlPolicy(false, List.of(), DNS)).allowed("api.vendor.vn"))
                .isFalse();
    }

    @Test
    void anAllowedHostStillPassesTheSsrfChecks() {
        assertThatThrownBy(() -> egress.allow("http://api.vendor.vn/x")).isInstanceOf(ApiException.class);
        // a listed name that resolves to a private address is refused (DNS rebinding)
        assertThatThrownBy(() -> egress.allow("https://rebind.vendor.vn/x")).isInstanceOf(RuntimeException.class);
    }
}

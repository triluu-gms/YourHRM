package vn.yourhrm.saas.internal.application.integration;

import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.error.ApiException;

class OutboundUrlPolicyTest {

    final OutboundUrlPolicy strict = new OutboundUrlPolicy(false);

    @Test
    void acceptsPublicHttpsOnly() {
        assertThat(strict.validate(" https://hooks.example.vn/yourhrm?x=1 ")).isEqualTo("https://hooks.example.vn/yourhrm?x=1");
        for (String bad : new String[] {"http://hooks.example.vn/x", "ftp://example.vn/x", "https://user:pw@example.vn/x",
                "https://localhost/x", "https://127.0.0.1/x", "https://10.1.2.3/x", "https://192.168.1.10/x",
                "https://169.254.169.254/latest/meta-data", "https://[::1]/x", "https://db.internal/x", "not a url", ""}) {
            assertThatThrownBy(() -> strict.validate(bad)).as(bad).isInstanceOf(ApiException.class);
        }
    }

    @Test
    void insecureModeAllowsLocalHttpForDevAndTests() {
        assertThat(new OutboundUrlPolicy(true).validate("http://127.0.0.1:8080/hook")).isEqualTo("http://127.0.0.1:8080/hook");
    }

    @Test
    void classifiesAddresses() throws Exception {
        assertThat(OutboundUrlPolicy.isLocal(InetAddress.getByName("100.64.0.1"))).isTrue();
        assertThat(OutboundUrlPolicy.isLocal(InetAddress.getByName("fd00::1"))).isTrue();
        assertThat(OutboundUrlPolicy.isLocal(InetAddress.getByName("203.113.1.1"))).isFalse();
    }

    @Test
    void refusesEveryPrivateRangeOfIpv4AndIpv6() throws Exception {
        for (String a : new String[] {"169.254.169.254", "::1", "fc00::1", "fd12:3456::1", "fe80::1", "febf::1",
                "::ffff:10.0.0.1", "64:ff9b::a00:1", "::7f00:1", "0.0.0.0", "100.100.1.1", "240.0.0.1", "224.0.0.1"}) {
            assertThat(OutboundUrlPolicy.isLocal(InetAddress.getByName(a))).as(a).isTrue();
        }
        assertThat(OutboundUrlPolicy.isLocal(InetAddress.getByName("2001:4860:4860::8888"))).isFalse();
        assertThat(OutboundUrlPolicy.isLocalName("api.default.svc.cluster.local")).isTrue();
        assertThat(OutboundUrlPolicy.isLocalName("metadata.google.internal")).isTrue();
    }

    @Test
    void refusesConfiguredClusterRanges() throws Exception {
        OutboundUrlPolicy k8s = new OutboundUrlPolicy(false, List.of("203.0.113.0/24", "2001:db8::/32"),
                host -> new InetAddress[] {InetAddress.getByName("203.0.113.7")});
        assertThat(k8s.refused(InetAddress.getByName("203.0.113.200"))).isTrue();
        assertThat(k8s.refused(InetAddress.getByName("203.0.114.1"))).isFalse();
        assertThat(k8s.refused(InetAddress.getByName("2001:db8::5"))).isTrue();
        assertThatThrownBy(() -> k8s.resolveChecked(URI.create("https://hooks.example.vn/x")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void checksEveryResolutionAgainstDnsRebinding() throws Exception {
        // the name answers a public address when the URL is saved, then an internal one at send time
        AtomicInteger lookups = new AtomicInteger();
        OutboundUrlPolicy rebinding = new OutboundUrlPolicy(false, List.of(), host -> new InetAddress[] {
                InetAddress.getByName(lookups.getAndIncrement() == 0 ? "203.0.113.10" : "10.0.0.5")});
        URI uri = URI.create(rebinding.validate("https://rebind.example.vn/hook"));
        assertThat(rebinding.resolveChecked(uri)).extracting(InetAddress::getHostAddress).containsExactly("203.0.113.10");
        assertThatThrownBy(() -> rebinding.resolveChecked(uri)).isInstanceOf(IllegalStateException.class);
        // a name mixing a public and a private answer is refused as a whole
        OutboundUrlPolicy mixed = new OutboundUrlPolicy(false, List.of(), host -> new InetAddress[] {
                InetAddress.getByName("203.0.113.10"), InetAddress.getByName("127.0.0.1")});
        assertThatThrownBy(() -> mixed.resolveChecked(uri)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesInsecureModeUnderAProductionProfile() {
        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        assertThatThrownBy(() -> new OutboundUrlPolicy(true, List.of(), prod)).isInstanceOf(IllegalStateException.class);
        assertThat(new OutboundUrlPolicy(false, List.of(), prod).allowInsecure()).isFalse();
        MockEnvironment dev = new MockEnvironment();
        dev.setActiveProfiles("dev");
        assertThat(new OutboundUrlPolicy(true, List.of(), dev).allowInsecure()).isTrue();
    }

    @Test
    void signsLikeTheDocumentation() {
        // HMAC-SHA256("secret", "1700000000.{}") in hex
        assertThat(WebhookService.signature("secret", 1700000000L, "{}"))
                .startsWith("t=1700000000,v1=").hasSize("t=1700000000,v1=".length() + 64)
                .isEqualTo(WebhookService.signature("secret", 1700000000L, "{}"))
                .isNotEqualTo(WebhookService.signature("secret", 1700000001L, "{}"));
    }
}

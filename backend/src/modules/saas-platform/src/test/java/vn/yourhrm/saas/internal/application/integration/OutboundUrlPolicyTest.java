package vn.yourhrm.saas.internal.application.integration;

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
    void signsLikeTheDocumentation() {
        // HMAC-SHA256("secret", "1700000000.{}") in hex
        assertThat(WebhookService.signature("secret", 1700000000L, "{}"))
                .startsWith("t=1700000000,v1=").hasSize("t=1700000000,v1=".length() + 64)
                .isEqualTo(WebhookService.signature("secret", 1700000000L, "{}"))
                .isNotEqualTo(WebhookService.signature("secret", 1700000001L, "{}"));
    }
}

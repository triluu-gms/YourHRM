package vn.yourhrm.saas.internal.infra.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.application.integration.OutboundUrlPolicy;

/** D-dev4-08: the transport connects to the addresses the policy checked, never follows redirects. */
class HttpWebhookTransportTest {

    @Test
    void connectsToTheCheckedAddressAndDoesNotFollowRedirects() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> got = new AtomicReference<>();
        server.createContext("/hook", ex -> {
            got.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8) + "|"
                    + ex.getRequestHeaders().getFirst("Host") + "|" + ex.getRequestHeaders().getFirst("X-Test"));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        server.createContext("/moved", ex -> {
            ex.getResponseHeaders().add("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/hook");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            // "pinned.invalid" exists only in the policy's resolver: the transport must use the checked addresses
            OutboundUrlPolicy policy = new OutboundUrlPolicy(true, List.of(),
                    host -> new InetAddress[] {InetAddress.getByName("127.0.0.1")});
            HttpWebhookTransport t = new HttpWebhookTransport(policy, Duration.ofSeconds(2), Duration.ofSeconds(2), 1024);
            assertThat(t.post(URI.create("http://pinned.invalid:" + port + "/hook"), Map.of("X-Test", "1"), "{\"a\":1}"))
                    .isEqualTo(204);
            assertThat(got.get()).isEqualTo("{\"a\":1}|pinned.invalid:" + port + "|1");
            got.set(null);
            assertThat(t.post(URI.create("http://pinned.invalid:" + port + "/moved"), Map.of(), "{}")).isEqualTo(302);
            assertThat(got.get()).isNull();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void readsOnlyTheStatusLine() throws Exception {
        HttpWebhookTransport t = new HttpWebhookTransport(new OutboundUrlPolicy(false), Duration.ofSeconds(1),
                Duration.ofSeconds(1), 1024);
        assertThat(t.statusOf(new ByteArrayInputStream("HTTP/1.1 503 Busy\r\nX: y\r\n\r\nbody".getBytes()))).isEqualTo(503);
    }
}

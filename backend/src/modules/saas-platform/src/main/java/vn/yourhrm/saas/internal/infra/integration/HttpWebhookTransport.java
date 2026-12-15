package vn.yourhrm.saas.internal.infra.integration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.integration.WebhookTransport;

/**
 * JDK HTTP client for the webhooks: no redirects (a redirect could lead to an internal address), short timeouts, the
 * response body discarded (never stored: it may hold anything).
 */
@Component
class HttpWebhookTransport implements WebhookTransport {

    private final HttpClient client;
    private final Duration timeout;

    HttpWebhookTransport(@Value("${yhrm.saas.webhooks.timeout:10s}") Duration timeout) {
        this.timeout = timeout;
        this.client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Override
    public int post(URI url, Map<String, String> headers, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(url).timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(b::header);
        return client.send(b.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}

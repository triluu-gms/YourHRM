package vn.yourhrm.saas.internal.application.integration;

import java.net.URI;
import java.util.Map;

/** Outbound HTTP of the webhooks (BR-SAAS-058); the default sends with the JDK client, tests may replace it. */
public interface WebhookTransport {

    /** The status code of the answer, or an exception when no answer came (timeout, refused, TLS...). */
    int post(URI url, Map<String, String> headers, String body) throws Exception;
}

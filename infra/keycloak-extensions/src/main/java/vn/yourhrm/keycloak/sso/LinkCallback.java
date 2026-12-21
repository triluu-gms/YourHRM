package vn.yourhrm.keycloak.sso;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.keycloak.util.JsonSerialization;

/**
 * D-dev3-15 (3): the call from Keycloak to the YourHRM backend's internal endpoint that decides a first SSO sign-in
 * ({@code SsoJitLinkService.decide}). Authenticated with its own client {@code yhrm-keycloak-callback} (client
 * credentials, never the backend's admin client); short timeouts; every failure is an exception the authenticator turns
 * into a refusal (fail-closed). The payload is the minimum the rule needs: broker alias, claim type, claim value,
 * whether the IdP verified the e-mail.
 */
public class LinkCallback {

    /** The backend's answer: linked to {@code identityId}, or refused with {@code reason}. */
    public record Answer(boolean linked, String identityId, String reason) {
    }

    /** Where and how to call; {@link #configured()} false = every first sign-in is refused. */
    public record Settings(String endpoint, String tokenUrl, String clientId, String clientSecret, Duration timeout) {

        public boolean configured() {
            return notBlank(endpoint) && notBlank(tokenUrl) && notBlank(clientId) && notBlank(clientSecret);
        }

        private static boolean notBlank(String s) {
            return s != null && !s.isBlank();
        }
    }

    private final Settings settings;
    private final HttpClient http;
    private volatile String token;
    private volatile long tokenExpiresAt;

    public LinkCallback(Settings settings) {
        this.settings = settings;
        this.http = HttpClient.newBuilder().connectTimeout(settings.timeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public Settings settings() {
        return settings;
    }

    public Answer decide(String brokerAlias, String claimType, String claimValue, boolean emailVerified)
            throws IOException, InterruptedException {
        if (!settings.configured()) {
            throw new IOException("yhrm-keycloak-callback is not configured");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("brokerAlias", brokerAlias);
        body.put("claimType", claimType);
        body.put("claimValue", claimValue);
        body.put("emailVerified", emailVerified);
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(settings.endpoint()))
                .timeout(settings.timeout())
                .header("Authorization", "Bearer " + token())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSerialization.writeValueAsString(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            if (res.statusCode() == 401) {
                token = null;
            }
            throw new IOException("SSO link callback answered " + res.statusCode());
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> a = JsonSerialization.readValue(res.body(), Map.class);
        return new Answer(Boolean.TRUE.equals(a.get("linked")), (String) a.get("identityId"), (String) a.get("reason"));
    }

    private String token() throws IOException, InterruptedException {
        String t = token;
        if (t != null && System.currentTimeMillis() < tokenExpiresAt) {
            return t;
        }
        String form = "grant_type=client_credentials&client_id=" + enc(settings.clientId()) + "&client_secret="
                + enc(settings.clientSecret());
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(settings.tokenUrl()))
                .timeout(settings.timeout())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new IOException("yhrm-keycloak-callback token request answered " + res.statusCode());
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> m = JsonSerialization.readValue(res.body(), Map.class);
        t = (String) m.get("access_token");
        long ttl = m.get("expires_in") instanceof Number n ? n.longValue() : 60;
        token = t;
        tokenExpiresAt = System.currentTimeMillis() + Math.max(0, ttl - 30) * 1000;
        return t;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}

package vn.yourhrm.saas.internal.web.integration;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import vn.yourhrm.saas.internal.application.integration.ApiClientService;
import vn.yourhrm.saas.internal.application.integration.ApiClientService.Token;
import vn.yourhrm.saas.internal.application.integration.PublicApiService;
import vn.yourhrm.saas.internal.application.integration.PublicApiService.Page;
import vn.yourhrm.saas.internal.application.integration.ApiCaller;
import vn.yourhrm.saas.internal.application.integration.IdempotencyService;
import vn.yourhrm.saas.internal.application.integration.WebhookService;
import vn.yourhrm.saas.internal.domain.integration.ApiScopes;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Subscription;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The public REST API, version 1 (BR-SAAS-055): {@code GET /api/public/v1/{resource}} (cursor pages) and
 * {@code GET /api/public/v1/{resource}/{id}} over the resources the modules publish, the OpenAPI 3 document, and the
 * OAuth 2.0 token endpoint (client credentials, BR-SAAS-056). Authentication, rate limits and idempotency are done by
 * the {@link PublicApiFilter}; the API client's scopes by {@link PublicApiService}.
 */
@RestController
@RequestMapping("/api/public")
class PublicApiController {

    private final PublicApiService api;
    private final ApiClientService clients;
    private final WebhookService webhooks;
    private final IdempotencyService idempotency;
    private final tools.jackson.databind.json.JsonMapper json;

    PublicApiController(PublicApiService api, ApiClientService clients, WebhookService webhooks,
            IdempotencyService idempotency, tools.jackson.databind.json.JsonMapper json) {
        this.api = api;
        this.clients = clients;
        this.webhooks = webhooks;
        this.idempotency = idempotency;
        this.json = json;
    }

    // ---------------------------------------------------------------- webhooks of the API client (BR-SAAS-058)

    @GetMapping("/v1/webhooks")
    @PublicEndpoint(reason = "Public API: the API client's webhook subscriptions, scope webhooks:read")
    public java.util.List<Subscription> webhooks() {
        ApiCaller c = require(ApiScopes.WEBHOOKS_READ, ApiScopes.WEBHOOKS_WRITE);
        return webhooks.list(c.apiClientId());
    }

    /**
     * Registers a subscription owned by the API client; the idempotency key is required (query parameter
     * {@code idempotencyKey}: request headers are not read by application code, ArchUnit rule of ADR-0003,
     * D-dev4-14): the same key with the same body answers the stored response (the secret included), with another
     * body 422.
     */
    @PostMapping(value = "/v1/webhooks", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PublicEndpoint(reason = "Public API: registers a webhook of the API client, scope webhooks:write")
    public ResponseEntity<String> createWebhook(@RequestParam(value = "idempotencyKey", required = false) String key,
            @RequestBody String body) {
        ApiCaller c = require(ApiScopes.WEBHOOKS_WRITE);
        if (key == null || !key.matches("^[A-Za-z0-9._:-]{8,128}$")) {
            throw ApiException.unprocessable("idempotency-key-required",
                    "An idempotencyKey of 8..128 characters [A-Za-z0-9._:-] is required");
        }
        String hash = ApiClientService.sha256("POST /v1/webhooks\n" + body);
        var stored = idempotency.find(c, key);
        if (stored.isPresent()) {
            if (!stored.get().requestSha256().equals(hash)) {
                throw ApiException.unprocessable("idempotency-key-reused",
                        "The idempotency key was used with another request");
            }
            return ResponseEntity.status(stored.get().status()).contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotent-Replayed", "true").body(stored.get().body());
        }
        WebhookService.NewSubscription n;
        try {
            n = json.readValue(body, WebhookService.NewSubscription.class);
        } catch (RuntimeException e) {
            throw ApiException.unprocessable("invalid-request", "The body is not a valid subscription");
        }
        String answer = json.writeValueAsString(webhooks.create(n, c.apiClientId()));
        idempotency.save(c, key, hash, 201, answer);
        return ResponseEntity.status(201).contentType(MediaType.APPLICATION_JSON).body(answer);
    }

    @DeleteMapping("/v1/webhooks/{id}")
    @PublicEndpoint(reason = "Public API: deletes a webhook of the API client, scope webhooks:write")
    public ResponseEntity<Void> deleteWebhook(@PathVariable UUID id) {
        ApiCaller c = require(ApiScopes.WEBHOOKS_WRITE);
        webhooks.delete(id, c.apiClientId());
        return ResponseEntity.noContent().build();
    }

    private static ApiCaller require(String... anyOf) {
        ApiCaller c = ApiCaller.current();
        for (String s : anyOf) {
            if (c.has(s)) {
                return c;
            }
        }
        throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "insufficient-scope",
                "The API client lacks the scope " + anyOf[0], Map.of("scope", anyOf[0]));
    }

    @GetMapping(value = "/v1/openapi.json", produces = MediaType.APPLICATION_JSON_VALUE)
    @PublicEndpoint(reason = "The API description is public, like any published API reference")
    public Map<String, Object> openApi(HttpServletRequest request) {
        String server = ServletUriComponentsBuilder.fromContextPath(request).path("/api/public/v1").toUriString();
        return api.openApi(server);
    }

    @PostMapping(value = "/oauth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    @PublicEndpoint(reason = "OAuth 2.0 token endpoint: the client authenticates with its client id and secret")
    public ResponseEntity<Token> token(@RequestParam MultiValueMap<String, String> form) {
        if (!"client_credentials".equals(form.getFirst("grant_type"))) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "unsupported_grant_type",
                    "Only grant_type=client_credentials is supported");
        }
        Token t = clients.issueToken(form.getFirst("client_id"), form.getFirst("client_secret"),
                form.getFirst("scope"));
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(t);
    }

    @GetMapping("/v1/{resource}")
    @PublicEndpoint(reason = "Public API: the API client is authenticated by PublicApiFilter, its scope checked by "
            + "PublicApiService")
    public Page list(@PathVariable String resource, @RequestParam Map<String, String> params) {
        return api.list(resource, params);
    }

    @GetMapping("/v1/{resource}/{id}")
    @PublicEndpoint(reason = "Public API: the API client is authenticated by PublicApiFilter, its scope checked by "
            + "PublicApiService")
    public Map<String, Object> get(@PathVariable String resource, @PathVariable UUID id,
            @RequestParam Map<String, String> params) {
        return api.get(resource, id, params);
    }
}

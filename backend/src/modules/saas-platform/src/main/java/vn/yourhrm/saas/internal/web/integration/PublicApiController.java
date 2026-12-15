package vn.yourhrm.saas.internal.web.integration;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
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

    PublicApiController(PublicApiService api, ApiClientService clients) {
        this.api = api;
        this.clients = clients;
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

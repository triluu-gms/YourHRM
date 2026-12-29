package vn.yourhrm.saas.internal.web.integration;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.integration.ApiClientService;
import vn.yourhrm.saas.internal.application.integration.ApiClientService.Change;
import vn.yourhrm.saas.internal.application.integration.ApiClientService.ClientView;
import vn.yourhrm.saas.internal.application.integration.ApiClientService.Issued;
import vn.yourhrm.saas.internal.application.integration.ApiClientService.NewClient;
import vn.yourhrm.saas.internal.domain.integration.ApiScopes;
import vn.yourhrm.saas.internal.infra.integration.ApiClientStore.Usage;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Tenant Admin screen of the API clients (BR-SAAS-056): create, rotate, change, revoke, usage per client. */
@RestController
@RequestMapping("/api/v1/saas/api-clients")
class ApiClientController {

    record Rotate(Boolean immediate) {
    }

    record Revoke(String reason) {
    }

    private final ApiClientService clients;

    ApiClientController(ApiClientService clients) {
        this.clients = clients;
    }

    @GetMapping("/scopes")
    @RequiresPermission(SaasPermissions.API_CLIENT_VIEW)
    public List<ApiScopes.Scope> scopes() {
        return ApiScopes.all();
    }

    @GetMapping
    @RequiresPermission(SaasPermissions.API_CLIENT_VIEW)
    public List<ClientView> list() {
        return clients.list();
    }

    @GetMapping("/{id}")
    @RequiresPermission(SaasPermissions.API_CLIENT_VIEW)
    public ClientView get(@PathVariable UUID id) {
        return clients.get(id);
    }

    @GetMapping("/{id}/usage")
    @RequiresPermission(SaasPermissions.API_CLIENT_VIEW)
    public List<Usage> usage(@PathVariable UUID id, @RequestParam(defaultValue = "30") int days) {
        return clients.usage(id, days);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.API_CLIENT_UPDATE)
    public Issued create(@RequestBody NewClient body) {
        return clients.create(body);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PutMapping("/{id}")
    @RequiresPermission(SaasPermissions.API_CLIENT_UPDATE)
    public ClientView update(@PathVariable UUID id, @RequestBody Change body) {
        return clients.update(id, body);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/{id}/rotate")
    @RequiresPermission(SaasPermissions.API_CLIENT_UPDATE)
    public Issued rotate(@PathVariable UUID id, @RequestBody(required = false) Rotate body) {
        return clients.rotate(id, body != null && Boolean.TRUE.equals(body.immediate()));
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/{id}/revoke")
    @RequiresPermission(SaasPermissions.API_CLIENT_UPDATE)
    public ClientView revoke(@PathVariable UUID id, @RequestBody Revoke body) {
        return clients.revoke(id, body == null ? null : body.reason());
    }
}

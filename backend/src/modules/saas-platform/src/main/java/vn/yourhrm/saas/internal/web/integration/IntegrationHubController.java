package vn.yourhrm.saas.internal.web.integration;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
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
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Descriptor;
import vn.yourhrm.saas.internal.application.integration.IntegrationHubService;
import vn.yourhrm.saas.internal.application.integration.IntegrationHubService.Change;
import vn.yourhrm.saas.internal.application.integration.IntegrationHubService.ConnectionView;
import vn.yourhrm.saas.internal.application.integration.IntegrationHubService.NewConnection;
import vn.yourhrm.saas.internal.application.integration.IntegrationHubService.RunView;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Tenant Admin screens of the integration hub (BR-SAAS-068): connectors, connections, credentials, runs. Test / run /
 * retry answer 202 with the queued (RUNNING) run; {@code GET /runs/{id}} follows it (D-dev4-15).
 */
@RestController
@RequestMapping("/api/v1/saas/integrations")
class IntegrationHubController {

    record RunRequest(String operation, Map<String, Object> input) {
    }

    record RetryRequest(Map<String, Object> input) {
    }

    record TransferAssessment(String reference) {
    }

    private final IntegrationHubService hub;

    IntegrationHubController(IntegrationHubService hub) {
        this.hub = hub;
    }

    @GetMapping("/connectors")
    @RequiresPermission(SaasPermissions.INTEGRATION_VIEW)
    public List<Descriptor> connectors() {
        return hub.catalogue();
    }

    @GetMapping("/connections")
    @RequiresPermission(SaasPermissions.INTEGRATION_VIEW)
    public List<ConnectionView> list() {
        return hub.list();
    }

    @GetMapping("/connections/{id}")
    @RequiresPermission(SaasPermissions.INTEGRATION_VIEW)
    public ConnectionView get(@PathVariable UUID id) {
        return hub.get(id);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/connections")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.INTEGRATION_UPDATE)
    public ConnectionView create(@RequestBody NewConnection body) {
        return hub.create(body);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PutMapping("/connections/{id}")
    @RequiresPermission(SaasPermissions.INTEGRATION_UPDATE)
    public ConnectionView update(@PathVariable UUID id, @RequestBody Change body) {
        return hub.update(id, body);
    }

    /** Credentials go in, never out. */
    @BlockedDuringImpersonation("CREDENTIAL")
    @PutMapping("/connections/{id}/credentials")
    @RequiresPermission(SaasPermissions.INTEGRATION_UPDATE)
    public ConnectionView credentials(@PathVariable UUID id, @RequestBody Map<String, String> body) {
        return hub.setCredentials(id, body);
    }

    /** Records the cross-border transfer assessment of a connector hosted outside Vietnam (D-dev4-15). */
    @BlockedDuringImpersonation("CREDENTIAL")
    @PutMapping("/connections/{id}/transfer-assessment")
    @RequiresPermission(SaasPermissions.INTEGRATION_UPDATE)
    public ConnectionView transferAssessment(@PathVariable UUID id, @RequestBody TransferAssessment body) {
        return hub.assessTransfer(id, body == null ? null : body.reference());
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @DeleteMapping("/connections/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(SaasPermissions.INTEGRATION_UPDATE)
    public void delete(@PathVariable UUID id) {
        hub.delete(id);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/connections/{id}/test")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @RequiresPermission(SaasPermissions.INTEGRATION_UPDATE)
    public RunView test(@PathVariable UUID id) {
        return hub.test(id);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/connections/{id}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @RequiresPermission(SaasPermissions.INTEGRATION_UPDATE)
    public RunView run(@PathVariable UUID id, @RequestBody RunRequest body) {
        return hub.run(id, body == null ? null : body.operation(), body == null ? null : body.input());
    }

    @GetMapping("/runs")
    @RequiresPermission(SaasPermissions.INTEGRATION_VIEW)
    public List<RunView> runs(@RequestParam(required = false) UUID connectionId,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "100") int limit) {
        return hub.runs(connectionId, status, limit);
    }

    @GetMapping("/runs/{runId}")
    @RequiresPermission(SaasPermissions.INTEGRATION_VIEW)
    public RunView runById(@PathVariable UUID runId) {
        return hub.run(runId);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/runs/{runId}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @RequiresPermission(SaasPermissions.INTEGRATION_UPDATE)
    public RunView retry(@PathVariable UUID runId, @RequestBody(required = false) RetryRequest body) {
        return hub.retry(runId, body == null ? null : body.input());
    }
}

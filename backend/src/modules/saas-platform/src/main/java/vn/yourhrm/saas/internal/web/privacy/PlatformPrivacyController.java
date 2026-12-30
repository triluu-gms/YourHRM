package vn.yourhrm.saas.internal.web.privacy;

import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_PUBLISHER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SECURITY_OFFICER;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.privacy.IncidentService;
import vn.yourhrm.saas.internal.application.privacy.IncidentService.IncidentView;
import vn.yourhrm.saas.internal.application.privacy.IncidentService.Note;
import vn.yourhrm.saas.internal.application.privacy.IncidentService.Notify;
import vn.yourhrm.saas.internal.application.privacy.IncidentService.ReportIncident;
import vn.yourhrm.saas.internal.application.privacy.IncidentService.Templates;
import vn.yourhrm.saas.internal.application.privacy.IncidentService.Transition;
import vn.yourhrm.saas.internal.application.privacy.RetentionAdminService;
import vn.yourhrm.saas.internal.application.privacy.RetentionAdminService.PolicyRequest;
import vn.yourhrm.saas.internal.infra.privacy.RetentionStore.PolicyRow;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Operator back-office privacy: the platform retention register (legal publisher, US-SAAS-039) and the breach
 * incident register with its 72 h countdown, checklist, templates and tenant notifications (security officer,
 * US-SAAS-045).
 */
@RestController
@RequestMapping("/api/v1/platform/privacy")
class PlatformPrivacyController {

    record Tenants(List<UUID> tenantIds) {
    }

    private final RetentionAdminService retention;
    private final IncidentService incidents;

    PlatformPrivacyController(RetentionAdminService retention, IncidentService incidents) {
        this.retention = retention;
        this.incidents = incidents;
    }

    private static <T> T call(Callable<T> op) {
        try {
            return PlatformContext.callAsOperator("OPERATOR", PlatformOperator.current().operatorId(), op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @GetMapping("/retention-policies")
    @RequiresPlatformRole(LEGAL_PUBLISHER)
    public List<PolicyRow> retention() {
        return call(retention::list);
    }

    @PutMapping("/retention-policies/{category}")
    @RequiresPlatformRole(LEGAL_PUBLISHER)
    public PolicyRow putRetention(@PathVariable String category, @RequestBody PolicyRequest body) {
        return call(() -> retention.put(category, body));
    }

    /** BR-SAAS-082 / D-dev2-12: the retention job applies (not only counts) this category. */
    @PutMapping("/retention-policies/{category}/apply")
    @RequiresPlatformRole(LEGAL_PUBLISHER)
    public PolicyRow putApply(@PathVariable String category, @RequestBody RetentionAdminService.ApplyRequest body) {
        return call(() -> retention.setApply(category, body));
    }

    @GetMapping("/incidents")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public List<IncidentView> incidents() {
        return call(incidents::list);
    }

    @GetMapping("/incidents/{id}")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public IncidentView incident(@PathVariable UUID id) {
        return call(() -> incidents.get(id));
    }

    @PostMapping("/incidents")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(SECURITY_OFFICER)
    public IncidentView report(@RequestBody ReportIncident body) {
        return call(() -> incidents.report(body));
    }

    @PostMapping("/incidents/{id}/tenants")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public IncidentView addTenants(@PathVariable UUID id, @RequestBody Tenants body) {
        return call(() -> incidents.addTenants(id, body == null ? null : body.tenantIds()));
    }

    @PostMapping("/incidents/{id}/transitions")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public IncidentView transition(@PathVariable UUID id, @RequestBody Transition body) {
        return call(() -> incidents.transition(id, body));
    }

    /** {@code kind} = timeline, evidence or checklist. */
    @PostMapping("/incidents/{id}/{kind}")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public IncidentView note(@PathVariable UUID id, @PathVariable String kind, @RequestBody Note body) {
        return call(() -> incidents.note(id, kind, body));
    }

    @GetMapping("/incidents/{id}/templates")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public Templates templates(@PathVariable UUID id) {
        return call(() -> incidents.templates(id));
    }

    @PostMapping("/incidents/{id}/notifications")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public IncidentView notifyTenant(@PathVariable UUID id, @RequestBody Notify body) {
        return call(() -> incidents.notifyTenant(id, body));
    }
}

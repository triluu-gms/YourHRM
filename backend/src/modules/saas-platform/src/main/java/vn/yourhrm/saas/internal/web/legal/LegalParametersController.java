package vn.yourhrm.saas.internal.web.legal;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.legal.LegalParameterViewService;
import vn.yourhrm.saas.internal.application.legal.LegalParameterViewService.EffectiveValues;
import vn.yourhrm.saas.internal.application.legal.LegalParameterViewService.PackView;
import vn.yourhrm.saas.internal.application.legal.OverrideSetService;
import vn.yourhrm.saas.internal.application.legal.OverrideSetService.CreateRequest;
import vn.yourhrm.saas.internal.application.legal.OverrideSetService.SetView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Legal parameters as a tenant sees them (BR-SAAS-032, US-SAAS-034 / 037): the published packs, the values in effect
 * on a date for a scope, and the tenant's override sets with their approval. Pack authoring is the operator
 * back-office's (yhrm_platform), not exposed here.
 */
@RestController
@RequestMapping("/api/v1/saas/legal-parameters")
class LegalParametersController {

    private final LegalParameterViewService views;
    private final OverrideSetService overrides;

    LegalParametersController(LegalParameterViewService views, OverrideSetService overrides) {
        this.views = views;
        this.overrides = overrides;
    }

    @GetMapping("/packs")
    @RequiresPermission(SaasPermissions.LEGAL_PARAM_VIEW)
    public List<PackView> packs() {
        return views.packs();
    }

    /** Values in effect on {@code asOf} (default today) for the tenant, a legal entity or a location of it. */
    @GetMapping("/values")
    @RequiresPermission(SaasPermissions.LEGAL_PARAM_VIEW)
    public EffectiveValues values(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) UUID legalEntityId, @RequestParam(required = false) UUID locationId,
            @RequestParam(required = false) String domain) {
        return views.effective(asOf, legalEntityId, locationId, domain);
    }

    @GetMapping("/override-sets")
    @RequiresPermission(SaasPermissions.LEGAL_PARAM_VIEW)
    public List<SetView> overrideSets() {
        return overrides.list();
    }

    @GetMapping("/override-sets/{id}")
    @RequiresPermission(SaasPermissions.LEGAL_PARAM_VIEW)
    public SetView overrideSet(@PathVariable UUID id) {
        return overrides.get(id);
    }

    /** A new DRAFT set: the full list of the tenant's overrides once it is approved (an empty list ends them all). */
    @PostMapping("/override-sets")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.LEGAL_PARAM_OVERRIDE)
    public SetView create(@RequestBody CreateRequest request) {
        return overrides.create(request);
    }

    @PostMapping("/override-sets/{id}/submit")
    @RequiresPermission(SaasPermissions.LEGAL_PARAM_OVERRIDE)
    public SetView submit(@PathVariable UUID id) {
        return overrides.submit(id);
    }
}

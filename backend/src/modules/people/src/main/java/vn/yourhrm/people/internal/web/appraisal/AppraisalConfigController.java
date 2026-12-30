package vn.yourhrm.people.internal.web.appraisal;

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
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.appraisal.AppraisalAccess;
import vn.yourhrm.people.internal.application.appraisal.AppraisalConfigService;
import vn.yourhrm.people.internal.application.appraisal.AppraisalConfigService.KpiInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalConfigService.KpiView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalConfigService.TemplateInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalConfigService.TemplateView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Appraisal templates (BR-PPL-090/094) and the KPI library (BR-PPL-091). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class AppraisalConfigController {

    private final AppraisalConfigService config;
    private final AppraisalAccess access;

    AppraisalConfigController(AppraisalConfigService config, AppraisalAccess access) {
        this.config = config;
        this.access = access;
    }

    /** Templates are read by managers and employees too (the form of their appraisal). */
    @GetMapping("/appraisal-templates")
    @RequiresPermission(PeoplePermissions.APPRAISAL_VIEW)
    public List<TemplateView> templates() {
        return config.templates();
    }

    @GetMapping("/appraisal-templates/{id}")
    @RequiresPermission(PeoplePermissions.APPRAISAL_VIEW)
    public TemplateView template(@PathVariable UUID id) {
        return config.template(id);
    }

    @PostMapping("/appraisal-templates")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public TemplateView createTemplate(@RequestBody TemplateInput in) {
        return config.createTemplate(in);
    }

    @PutMapping("/appraisal-templates/{id}")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public TemplateView updateTemplate(@PathVariable UUID id, @RequestBody TemplateInput in) {
        return config.updateTemplate(id, in);
    }

    /** PPL-P2C-05: any of hr.appraisal.view / update / review / calibrate (tenant catalogue, no personal data). */
    @GetMapping("/kpis")
    @PublicEndpoint(reason = AppraisalAccess.REASON)
    public List<KpiView> kpis(@RequestParam(required = false) Boolean activeOnly) {
        access.requireAnyHeld();
        return config.kpis(activeOnly);
    }

    @PostMapping("/kpis")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public KpiView createKpi(@RequestBody KpiInput in) {
        return config.createKpi(in);
    }

    @PutMapping("/kpis/{id}")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public KpiView updateKpi(@PathVariable UUID id, @RequestBody KpiInput in) {
        return config.updateKpi(id, in);
    }
}

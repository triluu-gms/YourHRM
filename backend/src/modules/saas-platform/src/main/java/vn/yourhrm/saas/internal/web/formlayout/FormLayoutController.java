package vn.yourhrm.saas.internal.web.formlayout;

import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.formlayout.FormLayoutService;
import vn.yourhrm.saas.internal.application.formlayout.FormLayoutService.DraftRequest;
import vn.yourhrm.saas.internal.application.formlayout.FormLayoutService.Effective;
import vn.yourhrm.saas.internal.application.formlayout.FormLayoutService.FormView;
import vn.yourhrm.saas.internal.application.formlayout.FormLayoutService.RevertRequest;
import vn.yourhrm.saas.internal.infra.formlayout.FormLayoutStore.FormSummary;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** No-code form customisation (BR-SAAS-028): the layout each form applies, and the versioned editor behind it. */
@RestController
@RequestMapping("/api/v1/saas/form-layouts")
class FormLayoutController {

    private final FormLayoutService layouts;

    FormLayoutController(FormLayoutService layouts) {
        this.layouts = layouts;
    }

    @GetMapping("/{formKey}/effective")
    @PublicEndpoint(reason = "Every user who opens a form applies its layout (order, labels, hidden): no data values")
    public Effective effective(@PathVariable String formKey) {
        return layouts.effective(formKey);
    }

    @GetMapping
    @RequiresPermission(value = SaasPermissions.FORM_LAYOUT_VIEW, tenantWide = true)
    public List<FormSummary> forms() {
        return layouts.forms();
    }

    @GetMapping("/{formKey}")
    @RequiresPermission(value = SaasPermissions.FORM_LAYOUT_VIEW, tenantWide = true)
    public FormView form(@PathVariable String formKey) {
        return layouts.form(formKey);
    }

    @PutMapping("/{formKey}/draft")
    @RequiresPermission(value = SaasPermissions.FORM_LAYOUT_UPDATE, tenantWide = true)
    public FormView saveDraft(@PathVariable String formKey, @RequestBody DraftRequest body) {
        return layouts.saveDraft(formKey, body);
    }

    @DeleteMapping("/{formKey}/draft")
    @RequiresPermission(value = SaasPermissions.FORM_LAYOUT_UPDATE, tenantWide = true)
    public FormView discardDraft(@PathVariable String formKey) {
        return layouts.discardDraft(formKey);
    }

    @PostMapping("/{formKey}/draft/publish")
    @RequiresPermission(value = SaasPermissions.FORM_LAYOUT_UPDATE, tenantWide = true)
    public FormView publish(@PathVariable String formKey) {
        return layouts.publish(formKey);
    }

    @PostMapping("/{formKey}/versions/{version}/revert")
    @RequiresPermission(value = SaasPermissions.FORM_LAYOUT_UPDATE, tenantWide = true)
    public FormView revert(@PathVariable String formKey, @PathVariable int version,
            @RequestBody(required = false) RevertRequest body) {
        return layouts.revert(formKey, version, body);
    }

    @PostMapping("/{formKey}/reset")
    @RequiresPermission(value = SaasPermissions.FORM_LAYOUT_UPDATE, tenantWide = true)
    public FormView reset(@PathVariable String formKey) {
        return layouts.reset(formKey);
    }
}

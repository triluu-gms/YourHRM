package vn.yourhrm.saas.internal.web.reporting;

import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.api.StatutoryTemplates.Template;
import vn.yourhrm.saas.api.StatutoryTemplates.Validation;
import vn.yourhrm.saas.internal.application.reporting.StatutoryTemplateService;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The published statutory templates for tenants (BR-SAAS-052, US-SAAS-050 / 051): which form version is in force for
 * a reporting period, and the validation of an XML file against that version's XSD, with every error by element and
 * line, before it is uploaded to the portal.
 */
@RestController
@RequestMapping("/api/v1/saas/statutory-templates")
class StatutoryTemplateController {

    private final StatutoryTemplateService templates;

    StatutoryTemplateController(StatutoryTemplateService templates) {
        this.templates = templates;
    }

    /** Published versions (without the XSD text), of one form or all. */
    @GetMapping
    @RequiresPermission(SaasPermissions.STATUTORY_TEMPLATE_VIEW)
    public List<Template> list(@RequestParam(name = "formCode", required = false) String formCode) {
        return templates.published(formCode);
    }

    /** The version of {@code formCode} in force for the period date (404 when none). */
    @GetMapping("/{formCode}/in-force")
    @RequiresPermission(SaasPermissions.STATUTORY_TEMPLATE_VIEW)
    public Template inForce(@PathVariable String formCode,
            @RequestParam(name = "period") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate period) {
        return templates.resolve(formCode, period)
                .orElseThrow(() -> ApiException.notFound("statutory template", formCode + "@" + period));
    }

    /** Validates the XML body against the XSD of the version in force for the period. */
    @PostMapping(value = "/{formCode}/validate", consumes = {"application/xml", "text/xml",
        "application/octet-stream"})
    @RequiresPermission(SaasPermissions.STATUTORY_TEMPLATE_VIEW)
    public Validation validate(@PathVariable String formCode,
            @RequestParam(name = "period") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate period,
            @RequestBody byte[] xml) {
        return templates.validateXml(formCode, period, xml);
    }
}

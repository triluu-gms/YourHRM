package vn.yourhrm.payroll.internal.web.template;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.template.StarterTemplateService;
import vn.yourhrm.payroll.internal.application.template.StarterTemplateService.ApplyRequest;
import vn.yourhrm.payroll.internal.application.template.StarterTemplateService.ApplyResult;
import vn.yourhrm.payroll.internal.application.template.StarterTemplateService.TemplateView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The Vietnamese payroll starter template (BR-PAY-011): its content, applying it (idempotent: only what is missing is
 * created) and the history of applications.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/starter-template")
class StarterTemplateController {

    private final StarterTemplateService service;

    StarterTemplateController(StarterTemplateService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.TEMPLATE_APPLY)
    public TemplateView template() {
        return service.template();
    }

    @GetMapping("/applications")
    @RequiresPermission(PayrollPermissions.TEMPLATE_APPLY)
    public List<Map<String, Object>> applications() {
        return service.applications();
    }

    @PostMapping("/apply")
    @RequiresPermission(PayrollPermissions.TEMPLATE_APPLY)
    public ApplyResult apply(@RequestBody(required = false) ApplyRequest req) {
        return service.apply(req);
    }
}

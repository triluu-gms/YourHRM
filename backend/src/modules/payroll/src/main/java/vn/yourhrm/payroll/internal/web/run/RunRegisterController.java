package vn.yourhrm.payroll.internal.web.run;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Register;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Variance;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The payroll register and variance report of a run (BR-PAY-075, US-PAY-035), as JSON or Excel. {@code components}
 * picks and orders the component columns of the register; {@code thresholdPct} overrides the variance threshold of
 * the run exception setting; {@code lang=en} writes the Excel files in English.
 */
@Entitled(value = "module.pay", legalEntityOf = "pay.run")
@RestController
@RequestMapping("/api/v1/payroll/runs/{id}")
class RunRegisterController {

    private static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final RunRegisterService register;

    RunRegisterController(RunRegisterService register) {
        this.register = register;
    }

    @GetMapping("/register")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public Register register(@PathVariable UUID id, @RequestParam(required = false) List<String> components) {
        return register.register(id, components);
    }

    @GetMapping("/register/xlsx")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public ResponseEntity<byte[]> registerXlsx(@PathVariable UUID id,
            @RequestParam(required = false) List<String> components, @RequestParam(required = false) String lang) {
        return xlsx(register.registerXlsx(id, components, lang), "payroll-register-" + id + ".xlsx");
    }

    @GetMapping("/variance")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public Variance variance(@PathVariable UUID id, @RequestParam(required = false) BigDecimal thresholdPct) {
        return register.variance(id, thresholdPct);
    }

    @GetMapping("/variance/xlsx")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public ResponseEntity<byte[]> varianceXlsx(@PathVariable UUID id,
            @RequestParam(required = false) BigDecimal thresholdPct, @RequestParam(required = false) String lang) {
        return xlsx(register.varianceXlsx(id, thresholdPct, lang), "payroll-variance-" + id + ".xlsx");
    }

    private static ResponseEntity<byte[]> xlsx(byte[] file, String name) {
        return ResponseEntity.ok().contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"").body(file);
    }
}
